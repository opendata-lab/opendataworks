"""Smoke-test MCP service tokens, delegated spaces and table visibility on a disposable portal."""

import argparse
from contextlib import ExitStack
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
from urllib.error import HTTPError
from urllib.parse import unquote, urlencode, urlsplit
from urllib.request import HTTPCookieProcessor, Request, build_opener


def check(label, condition):
    if not condition:
        raise RuntimeError(label)
    print("PASS", label, flush=True)


class Portal:
    def __init__(self, base_url):
        self.base = base_url.rstrip("/")
        self.session = build_opener(HTTPCookieProcessor(CookieJar()))
        self.mcp_client = build_opener()

    def request(self, method, path, body=None, headers=None, session=True, expected=200):
        headers = {**(headers or {}), "Content-Type": "application/json"}
        request = Request(self.base + path, json.dumps(body).encode() if body is not None else None,
                          headers, method=method)
        client = self.session if session else self.mcp_client
        try:
            response = client.open(request, timeout=60)
        except HTTPError as error:
            response = error
        with response:
            if response.code != expected:
                raise RuntimeError(f"{method} {path}: expected HTTP {expected}, got {response.code}")
            if expected == 200 and not session and response.headers.get("Mcp-Session-Id"):
                raise RuntimeError("MCP unexpectedly returned a session ID")
            if expected in (400, 401, 405):
                return {}
            raw = response.read().decode()
            if response.headers.get_content_type() == "text/event-stream":
                raw = "\n".join(line[5:].lstrip() for line in raw.splitlines() if line.startswith("data:"))
            return json.loads(raw) if raw else {}

    def api(self, method, path, body=None):
        response = self.request(method, path, body)
        if response.get("code") != 200:
            raise RuntimeError(f"{method} {path}: portal returned code {response.get('code')}")
        return response.get("data")

    def rpc(self, token, method, params, *, user=None, agent=None, path="/mcp/", status=200):
        headers = {"Accept": "application/json, text/event-stream"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if user:
            headers["X-Agent-User-Name"] = user
        if agent:
            headers["X-Agent-Id"] = agent
        return self.request("POST", path, {"jsonrpc": "2.0", "id": 1, "method": method, "params": params},
                            headers, session=False, expected=status)

    def tool(self, token, name, space=None, *, user=None, agent=None, path="/mcp/", status=200, error=False,
             **arguments):
        if space is not None:
            arguments["spaceId"] = space
        reply = self.rpc(token, "tools/call", {"name": name, "arguments": arguments},
                         user=user, agent=agent, path=path, status=status)
        if status != 200:
            return reply["message"]
        result = reply.get("result", {})
        if not result or bool(result.get("isError")) != error:
            raise RuntimeError(f"{name} in space {space}: expected {'tool error' if error else 'success'}")
        return result["content"][0]["text"] if error else result["structuredContent"]


def fixtures(portal, cleanup, args, suffix):
    spaces = []
    dsn = mysql_dsn(args.db_dsn)
    admin = portal.api("GET", "/auth/me")["userId"]
    for label, existing in zip(("sales", "finance"), (args.space_id, args.finance_space_id)):
        space = existing
        if space is None:
            space = portal.api("POST", "/v1/spaces", {
                "name": f"mcp-smoke-{label}-{suffix}", "dolphinConfigId": args.dolphin_config_id,
            })["id"]
            print(f"Created space {space} for {label}", flush=True)
        members = f"/v1/spaces/{space}/members"
        entries = portal.api("GET", members)
        if label == "finance" and any(m["subjectType"] == "ALL" for m in entries):
            raise RuntimeError("Use a private finance fixture space to test access before adding ALL")
        admin_member = next((m for m in entries if m["subjectType"] == "USER"
                             and str(m["subjectId"]) == str(admin)), None)
        if not admin_member:
            member(portal, cleanup, space, "USER", admin, "ADMIN")
        elif admin_member["role"] != "ADMIN":
            path = f"{members}/USER/{admin}"
            portal.api("PUT", path, {"role": "ADMIN"})
            cleanup.callback(portal.api, "PUT", path, {"role": admin_member["role"]})
        source_path = f"/v1/spaces/{space}/datasources"
        entry = args.accounts[label]
        database, table = entry["table"].split(".")
        if not all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", name) for name in (database, table)):
            raise RuntimeError("Use simple database.table fixture names")
        source_name = f"mcp-smoke-{suffix}-{label}"
        result = portal.api("POST", source_path, {
            "sourceType": "MYSQL", "feHost": dsn.hostname, "fePort": dsn.port or 3306,
            "clusterName": source_name, "defaultDatabase": database, "accounts": entry["accounts"],
        })
        source_id = result["id"]
        cleanup.callback(portal.api, "DELETE", f"{source_path}/{source_id}")
        check(f"{label} datasource has isolated read-only access", result["roIsolated"])
        spaces.append((space, source_name, database, table))
    return spaces


def member(portal, cleanup, space, kind, subject, role):
    collection = f"/v1/spaces/{space}/members"
    path = f"{collection}/{kind}/{subject}"
    portal.api("POST", collection, {"subjectType": kind, "subjectId": subject, "role": role})
    cleanup.callback(portal.api, "DELETE", path)
    return path


def account(portal, cleanup, kind, name, password=None):
    body = {"accountType": kind, "nickname": name}
    if password:
        body.update(username=name, password=password)
    subject = portal.api("POST", "/v1/users", body)["id"]
    cleanup.callback(portal.api, "DELETE", f"/v1/users/{subject}")
    return subject


def token_for(portal, cleanup, subject):
    path = f"/v1/users/{subject}/tokens"
    issued = portal.api("POST", path, {"name": "MCP smoke", "expiresInDays": 1})
    token_path = f"{path}/{issued['id']}"
    cleanup.callback(portal.api, "DELETE", token_path)
    return issued["token"], token_path


def mysql_dsn(value):
    parsed = urlsplit(value)
    if parsed.scheme != "mysql" or not parsed.hostname:
        raise ValueError("Expected a mysql:// DSN")
    return parsed


def audit(dsn, space, user, service, marker):
    endpoint = mysql_dsn(dsn)
    # The DSN account needs SELECT on the platform's data_query_history.
    statement = ("SELECT executed_by,agent_id,reported_agent_id FROM data_query_history "
                 f"WHERE space_id={int(space)} AND reported_agent_id='{marker}' ORDER BY id DESC LIMIT 1")
    result = subprocess.run(
        ["mysql", "--no-defaults", "--batch", "--skip-column-names", "--protocol=TCP", "--host", endpoint.hostname,
         "--port", str(endpoint.port or 3306), "--user", unquote(endpoint.username or ""),
         "--database", unquote(endpoint.path.lstrip("/")), "--execute", statement],
        env={**os.environ, "MYSQL_PWD": unquote(endpoint.password or "")},
        capture_output=True, text=True, timeout=30,
    )
    check("new user's audit row records executor, service caller and reported agent",
          result.returncode == 0 and result.stdout.strip().split("\t") == [str(user), str(service), marker])


def scope(portal, cleanup, args, sales, finance, suffix):
    s, _, sales_db, sales_table = sales
    f, _, finance_db, finance_table = finance
    both_name, one_name, new_name = (f"mcp_{suffix}_{label}" for label in ("both", "one", "new"))
    password = secrets.token_urlsafe(24)
    both = account(portal, cleanup, "USER", both_name, password)
    one = account(portal, cleanup, "USER", one_name, password)
    sales_service = account(portal, cleanup, "SERVICE", f"smoke sales {suffix}")
    finance_service = account(portal, cleanup, "SERVICE", f"smoke finance {suffix}")
    sales_member = member(portal, cleanup, s, "SERVICE", sales_service, "VIEWER")
    finance_member = member(portal, cleanup, f, "SERVICE", finance_service, "VIEWER")
    member(portal, cleanup, s, "USER", both, "ADMIN")
    member(portal, cleanup, f, "USER", both, "ADMIN")
    member(portal, cleanup, s, "USER", one, "VIEWER")
    sales_token, _ = token_for(portal, cleanup, sales_service)
    finance_token, _ = token_for(portal, cleanup, finance_service)

    def roles(token, user=None):
        return {item["spaceId"]: item["role"]
                for item in portal.tool(token, "odw_list_my_spaces", user=user)["spaces"]}

    def query(token, space, database, user=None, status=200, agent=None):
        table = {sales_db: sales_table, finance_db: finance_table}[database]
        return portal.tool(token, "odw_query_readonly", space, user=user, status=status, agent=agent,
                           database=database, sql=f"SELECT CURRENT_USER() AS smoke_login, COUNT(*) AS n FROM {table}")

    tools = portal.rpc(sales_token, "tools/list", {})["result"]["tools"]
    check("both stateless routes list the same 24 tools",
          len(tools) == 24 and {t["name"] for t in tools}
          == {t["name"] for t in portal.rpc(sales_token, "tools/list", {}, path="/mcp")["result"]["tools"]})
    for path in ("/mcp", "/mcp/"):
        for method in ("GET", "DELETE"):
            portal.request(method, path, headers={"Authorization": "Bearer " + sales_token},
                           session=False, expected=405)
    portal.tool(sales_token, "odw_list_workflows", s, error=True, unknown=True)
    check("stateless routes reject GET and DELETE, and tool schemas reject unknown arguments", True)
    portal.rpc(None, "tools/list", {}, status=401)
    portal.rpc(sales_token, "tools/list", {}, user="invalid username!", status=400)
    portal.request("GET", "/v1/users", headers={"Authorization": "Bearer " + sales_token},
                   session=False, expected=401)
    check("MCP requires a service token and validates the username; portal rejects the service token", True)
    check("service-only calls use the service's explicit scope",
          roles(sales_token) == {s: "VIEWER"} and bool(query(sales_token, s, sales_db)["rows"]))
    alternate = portal.tool(sales_token, "odw_list_my_spaces", user=both_name, path="/mcp")["spaces"]
    portal.tool(sales_token, "odw_search_tables", f, user=both_name, path="/mcp", status=403, database=finance_db)
    check("the path without a trailing slash enforces the same scope",
          {item["spaceId"]: item["role"] for item in alternate} == {s: "VIEWER"})
    for token, allowed, denied, db in ((sales_token, s, f, finance_db), (finance_token, f, s, sales_db)):
        check(f"dual-member user only lists space {allowed}", roles(token, both_name) == {allowed: "VIEWER"})
        allowed_db = sales_db if allowed == s else finance_db
        portal.tool(token, "odw_search_tables", allowed, user=both_name, database=allowed_db)
        portal.tool(token, "odw_search_tables", denied, user=both_name, status=403, database=db)
        query(token, denied, db, both_name, status=403)
        check(f"cross-space search and query return HTTP 403 for space {denied}", True)
    result = query(sales_token, s, sales_db, both_name, agent=f"mcp-{suffix}-viewer")
    session = Portal(args.base_url)
    session.api("POST", "/auth/login", {"username": both_name, "password": password})
    history = session.api("GET", f"/v1/data-query/history?spaceId={s}")["records"]
    row = next((r for r in history if r["reportedAgentId"] == f"mcp-{suffix}-viewer"), {})
    viewer = args.accounts["sales"]["accounts"]["VIEWER"]["username"]
    check("ADMIN delegated through VIEWER uses the VIEWER login and records both identities",
          result["rows"][0]["smoke_login"].split("@", 1)[0] == viewer
          and str(row.get("executedBy")) == str(both) and str(row.get("agentId")) == str(sales_service))
    portal.tool(sales_token, "odw_update_table_metadata", s, user=both_name, status=403,
                database=sales_db, table=sales[3], tableComment="MCP smoke: should be rejected")
    check("lower-role viewer cannot use write tools", True)
    check("sales-only user has an empty scope with the finance service", roles(finance_token, one_name) == {})
    query(finance_token, f, finance_db, one_name, status=403)

    users_path = "/v1/users?" + urlencode({"keyword": new_name, "accountType": "USER"})
    check("delegated username starts absent", portal.api("GET", users_path) == [])
    try:
        denied = query(finance_token, f, finance_db, new_name, status=403)
    finally:
        users = portal.api("GET", users_path)
        for user in users:
            cleanup.callback(portal.api, "DELETE", f"/v1/users/{user['id']}")
    check("private-space 403 still auto-provisions the unknown user",
          f"你还不是空间 {f} 的成员" in denied and len(users) == 1
          and users[0]["username"] == new_name and users[0]["source"] == "MCP")
    new_user = users[0]["id"]
    with ExitStack() as temporary:
        member(portal, temporary, f, "USER", new_user, "VIEWER")
        check("newly added user can query private finance", bool(query(finance_token, f, finance_db, new_name)["rows"]))
    member(portal, cleanup, f, "ALL", 0, "VIEWER")
    check("ALL grants delegated VIEWER scope through the finance service", roles(finance_token, one_name) == {f: "VIEWER"}
          and bool(query(finance_token, f, finance_db, one_name)["rows"]))
    fresh_name = f"mcp_{suffix}_public"
    marker = f"mcp-{suffix}-public"
    try:
        result = query(finance_token, f, finance_db, fresh_name, agent=marker)
    finally:
        users = portal.api("GET", "/v1/users?" + urlencode({"keyword": fresh_name, "accountType": "USER"}))
        for user in users:
            cleanup.callback(portal.api, "DELETE", f"/v1/users/{user['id']}")
    check("first request to public finance provisions a user and returns rows",
          bool(result["rows"]) and len(users) == 1 and users[0]["source"] == "MCP")
    query(sales_token, f, finance_db, fresh_name, status=403)
    check("ALL does not extend the sales service's scope",
          roles(sales_token, fresh_name) == {} and roles(finance_token) == {f: "VIEWER"})
    if args.audit_dsn:
        audit(args.audit_dsn, f, users[0]["id"], finance_service, marker)
    else:
        print("SKIP auto-provisioned query audit (pass --audit-dsn to check the stored row)", flush=True)
    portal.api("PUT", finance_member, {"role": "ADMIN"})
    check("an ADMIN service remains limited to the delegated user's VIEWER role",
          roles(finance_token) == {f: "ADMIN"} and roles(finance_token, one_name) == {f: "VIEWER"})
    portal.api("PUT", sales_member, {"role": "DEVELOPER"})
    return sales_token, finance_token, both_name


def visibility(portal, cleanup, sales, finance, tokens, suffix):
    s, source, sales_db, sales_table = sales
    f, _, finance_db, finance_table = finance
    sales_token, finance_token, user = tokens

    def ddl(token, space, database, table, **options):
        return portal.tool(token, "odw_get_table_ddl", space, user=user, database=database, table=table, **options)

    def table_id(token, space, database, table):
        deadline = time.monotonic() + 60
        while True:
            result = ddl(token, space, database, table)
            if "table_id" in result and result["table_id"] is not None:
                return result["table_id"], result["cluster_id"]
            if time.monotonic() >= deadline:
                raise RuntimeError(f"Metadata collection has not registered {database}.{table}")
            time.sleep(2)

    sales_id, sales_cluster = table_id(sales_token, s, sales_db, sales_table)
    hidden_id, finance_cluster = table_id(finance_token, f, finance_db, finance_table)
    check("visible DDL returns catalog IDs for both spaces on the shared endpoint",
          sales_id != hidden_id and sales_cluster == finance_cluster)
    hidden = ddl(sales_token, s, finance_db, finance_table, error=True)
    absent = ddl(sales_token, s, finance_db, f"mcp_missing_{suffix}", error=True)
    check("A4 hidden registered DDL and absent DDL return the same denial", hidden == absent)

    name = f"mcp_smoke_{suffix}"
    task = {"taskName": name, "taskType": "batch", "engine": "dolphin", "dolphinNodeType": "SQL",
            "datasourceName": source, "taskSql": f"INSERT INTO {sales_db}.{sales_table} SELECT 1"}

    def sales_tool(tool, **arguments):
        return portal.tool(sales_token, tool, s, user=user, **arguments)

    params = f"?spaceId={s}"

    def remove_tasks():
        tasks = portal.api("GET", f"/v1/tasks{params}&taskName={name}")["records"]
        for task in tasks:
            if task["taskName"] == name:
                portal.api("DELETE", f"/v1/tasks/{task['id']}{params}")

    cleanup.callback(remove_tasks)
    denied = sales_tool("odw_create_task", task=task, inputTableIds=[hidden_id], outputTableIds=[sales_id], error=True)
    check("A1 create denies hidden input before writing a task",
          "任务血缘包含不存在或不可见的表" in denied
          and not portal.api("GET", f"/v1/tasks/check-task-name{params}&taskName={name}"))
    created = sales_tool("odw_create_task", task=task, inputTableIds=[], outputTableIds=[sales_id])
    task_id = created["id"]
    path = f"/v1/tasks/{task_id}"
    denied = sales_tool("odw_update_task", taskId=task_id, task={"taskDesc": "denied update"},
                        outputTableIds=[hidden_id], error=True)
    lineage = portal.api("GET", path + "/lineage" + params)
    check("A1 partial update denies hidden output and preserves the saved task and lineage",
          "任务血缘包含不存在或不可见的表" in denied and not lineage["inputTableIds"]
          and lineage["outputTableIds"] == [sales_id]
          and portal.api("GET", path + params).get("taskDesc") != "denied update")
    sql = f"INSERT INTO {sales_db}.{sales_table} SELECT * FROM {finance_db}.{finance_table}"
    updated = sales_tool("odw_update_task", taskId=task_id, task={"taskSql": sql}, outputTableIds=[sales_id])
    check("A2 hidden SQL reference does not require a catalog lineage ID",
          updated["taskSql"] == sql and not portal.api("GET", path + "/lineage" + params)["inputTableIds"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.getenv("ODW_BASE_URL", "http://127.0.0.1:8082/api"))
    parser.add_argument("--admin-username", default=os.getenv("ODW_ADMIN_USERNAME", "admin"))
    parser.add_argument("--admin-password", default=os.getenv("ODW_ADMIN_PASSWORD"))
    parser.add_argument("--db-dsn", default=os.getenv("ODW_DB_DSN"), help="shared fixture endpoint mysql://host:port")
    parser.add_argument("--accounts-file", default=os.getenv("ODW_ACCOUNTS_FILE"), type=Path,
                        help="private JSON with sales/finance table and four database accounts")
    parser.add_argument("--audit-dsn", default=os.getenv("ODW_AUDIT_DSN"),
                        help="optional platform mysql://user:password@host:port/db; uses mysql CLI")
    for name in ("space-id", "finance-space-id", "dolphin-config-id"):
        parser.add_argument("--" + name, type=int, default=os.getenv("ODW_" + name.upper().replace("-", "_")))
    args = parser.parse_args()
    if not all((args.admin_password, args.db_dsn, args.accounts_file)):
        parser.error("supply the admin password, DB DSN and accounts file via args or environment")
    if not args.dolphin_config_id and not (args.space_id and args.finance_space_id):
        parser.error("supply both existing space IDs, or a Dolphin config ID to create missing spaces")
    if args.space_id is not None and args.space_id == args.finance_space_id:
        parser.error("sales and finance must be different spaces")

    args.accounts = json.loads(args.accounts_file.read_text(encoding="utf-8"))
    if args.accounts["sales"]["table"].split(".")[0] == args.accounts["finance"]["table"].split(".")[0]:
        parser.error("sales and finance fixtures must use different databases")
    portal = Portal(args.base_url)
    portal.api("POST", "/auth/login", {"username": args.admin_username, "password": args.admin_password})
    suffix = secrets.token_hex(5)
    with ExitStack() as cleanup:
        sales, finance = fixtures(portal, cleanup, args, suffix)
        tokens = scope(portal, cleanup, args, sales, finance, suffix)
        visibility(portal, cleanup, sales, finance, tokens, suffix)
        service = account(portal, cleanup, "SERVICE", f"smoke revoke {suffix}")
        token, revoke = token_for(portal, cleanup, service)
        portal.rpc(token, "tools/list", {})
        portal.api("DELETE", revoke)
        portal.rpc(token, "tools/list", {}, status=401)
        check("revoked service token is rejected", True)
    check("MCP smoke finished and temporary fixtures were cleaned", True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, KeyError, subprocess.SubprocessError) as error:
        print(f"FAIL {error}", file=sys.stderr)
        sys.exit(1)
