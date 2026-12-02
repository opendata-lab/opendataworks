#!/usr/bin/env python3
"""Shared helpers for SeaTunnel batch sync pre-coding checks."""
import json
import os
import pathlib
import subprocess
import time
import urllib.parse
import urllib.request

WORK_DIR = pathlib.Path(__file__).resolve().parent
LOGS_DIR = WORK_DIR / "logs"

DS_BASE = "http://127.0.0.1:12355/dolphinscheduler"
PROJECT_NAME = "odw-pc-precode"
ENV_NAME = "odw_pc_seatunnel_env"

DORIS_FE_HOST = "172.30.80.2"
DORIS_FE_HTTP_PORT = 8030
DORIS_FE_QUERY_PORT = 9030
DORIS_DB = "odw_pc_db"
DORIS_USER = "odw_pc_doris_sync"
DORIS_PWD = "PcDorisSync9k7q"

MYSQL_CONTAINER = "odw-pc-mysql"
MYSQL_HOST = "odw-pc-mysql"
MYSQL_DB = "odw_pc_mysql_db"
MYSQL_USER = "odw_pc_mysql_sync"
MYSQL_PWD = "PcMysqlSync4m9x"

PG_CONTAINER = "odw-pc-pg"
PG_HOST = "odw-pc-pg"
PG_DB = "odw_pc_pgdb"
PG_SCHEMA = "odw_pc_pg_schema"
PG_USER = "odw_pc_pg_sync"
PG_PWD = "PcPgSync5n3z"

DOLPHIN_CONTAINER = "odw-pc-dolphin"

ALL_SECRETS = [DORIS_PWD, MYSQL_PWD, PG_PWD]


def http_req(method, path, data=None, headers=None, form=True):
    url = DS_BASE + path
    hdrs = dict(headers or {})
    body = None
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/x-www-form-urlencoded")
        else:
            body = json.dumps(data).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=body, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def wait_dolphin(timeout=180):
    start = time.time()
    while time.time() - start < timeout:
        try:
            with urllib.request.urlopen(DS_BASE + "/actuator/health", timeout=3) as r:
                if r.status == 200:
                    print(f"[OK] DolphinScheduler ready ({round(time.time()-start, 1)}s)")
                    return
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("DolphinScheduler did not become ready in time")


def login():
    res = http_req("POST", "/login", {"userName": "admin", "userPassword": "dolphinscheduler123"})
    assert res.get("code") == 0, f"Login failed: {res}"
    return {"sessionId": res["data"]["sessionId"]}


def ensure_secrets_file():
    subprocess.check_call(["bash", str(WORK_DIR / "setup_secrets.sh"), DOLPHIN_CONTAINER])


def run_sql_mysql(sql, database=None):
    cmd = ["docker", "exec", "-i", MYSQL_CONTAINER, "mysql", "-uroot", "-pPcMysqlRoot7a1", "-N", "-B"]
    if database:
        cmd.append(database)
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"MySQL SQL failed ({p.returncode}): {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_pg(sql):
    cmd = [
        "docker", "exec", "-i", PG_CONTAINER,
        "psql", "-U", "odw_pc_pgadmin", "-d", PG_DB, "-v", "ON_ERROR_STOP=1", "-At", "-F", "\t",
    ]
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"PG SQL failed ({p.returncode}): {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_doris(sql, user="root", password=None, database=None):
    cmd = [
        "docker", "exec", "-i", MYSQL_CONTAINER,
        "mysql", "-h", DORIS_FE_HOST, "-P", str(DORIS_FE_QUERY_PORT), f"-u{user}", "-N", "-B",
    ]
    if password is not None:
        cmd.append(f"-p{password}")
    if database:
        cmd.append(database)
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"Doris SQL failed ({p.returncode}): {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def ensure_doris_base():
    run_sql_doris(
        f"""
        CREATE DATABASE IF NOT EXISTS {DORIS_DB};
        CREATE USER IF NOT EXISTS '{DORIS_USER}'@'%' IDENTIFIED BY '{DORIS_PWD}';
        SET PASSWORD FOR '{DORIS_USER}'@'%' = PASSWORD('{DORIS_PWD}');
        GRANT SELECT_PRIV, LOAD_PRIV, ALTER_PRIV, CREATE_PRIV, DROP_PRIV ON {DORIS_DB}.* TO '{DORIS_USER}'@'%';
        """
    )
    # Verify login as dedicated Doris sync user
    ver = run_sql_doris("SELECT CURRENT_USER();", user=DORIS_USER, password=DORIS_PWD)
    print(f"[OK] Doris dedicated user verified: {ver}")


def ensure_dolphin_project_and_env(headers):
    proj_list = http_req("GET", "/projects/list", headers=headers)["data"] or []
    proj = next((p for p in proj_list if p["name"] == PROJECT_NAME), None)
    if not proj:
        res = http_req("POST", "/projects", {"projectName": PROJECT_NAME, "description": "precode checks"}, headers=headers)
        assert res["code"] == 0, res
        proj = res["data"]
    project_code = proj["code"]

    env_list = http_req("GET", "/environment/query-environment-list", headers=headers)["data"] or []
    st_env = next((e for e in env_list if e["name"] == ENV_NAME), None)
    if not st_env:
        env_config = (
            "export JAVA_HOME=/opt/java/openjdk\n"
            "export SEATUNNEL_HOME=/opt/seatunnel\n"
            "export PATH=$JAVA_HOME/bin:$SEATUNNEL_HOME/bin:$PATH\n"
            "source /etc/odw-sync-secrets.env\n"
        )
        res = http_req(
            "POST",
            "/environment/create",
            {
                "name": ENV_NAME,
                "config": env_config,
                "description": "SeaTunnel 2.3.13 + /etc/odw-sync-secrets.env",
                "workerGroups": json.dumps(["default"]),
            },
            headers=headers,
        )
        assert res["code"] == 0, res
        env_list = http_req("GET", "/environment/query-environment-list", headers=headers)["data"] or []
        st_env = next(e for e in env_list if e["name"] == ENV_NAME)
    env_code = st_env["code"]
    return project_code, env_code


def fetch_full_task_log(headers, task_instance_id, page_size=200):
    """Fetch ALL pages of a Dolphin task instance log via /log/detail."""
    skip = 0
    pages = 0
    chunks = []
    while True:
        res = http_req(
            "GET",
            f"/log/detail?taskInstanceId={task_instance_id}&skipLineNum={skip}&limit={page_size}",
            headers=headers,
        )
        assert res.get("code") == 0, f"log/detail failed: {res}"
        data = res.get("data") or {}
        msg = data.get("message") or ""
        line_num = data.get("lineNum")
        pages += 1
        if not msg:
            break
        chunks.append(msg)
        # Dolphin 3.2.2 returns lineNum = number of lines returned in this chunk (or cumulative)
        # Advance by actual newline count to be immune to lineNum semantics, and stop if < page_size
        chunk_lines = msg.count("\n")
        if chunk_lines == 0:
            chunk_lines = 1
        if isinstance(line_num, int) and line_num > skip:
            next_skip = line_num
        else:
            next_skip = skip + chunk_lines
        if next_skip <= skip:
            break
        skip = next_skip
        if chunk_lines < page_size:
            # Do one extra probe to verify EOF if needed, or break if Dolphin returned fewer than limit
            # Wait: check one more page just in case line_num semantics differ
            probe = http_req(
                "GET",
                f"/log/detail?taskInstanceId={task_instance_id}&skipLineNum={skip}&limit={page_size}",
                headers=headers,
            )
            probe_msg = (probe.get("data") or {}).get("message") or ""
            pages += 1
            if not probe_msg:
                break
            chunks.append(probe_msg)
            p_lines = probe_msg.count("\n") or 1
            skip += p_lines
    full_text = "".join(chunks)
    return full_text, pages, full_text.count("\n")


def run_seatunnel_task(
    headers,
    project_code,
    env_code,
    check_dir_name,
    run_label,
    task_name,
    hocon,
    global_params=None,
    start_params=None,
    timeout=180,
):
    """Create a single-node Dolphin SEATUNNEL workflow, run it, save full logs, scan for secrets."""
    codes = http_req("GET", f"/projects/{project_code}/task-definition/gen-task-codes?genNum=1", headers=headers)["data"]
    t_code = codes[0]
    task_defs = [
        {
            "code": t_code,
            "version": 1,
            "name": task_name,
            "description": run_label,
            "taskType": "SEATUNNEL",
            "taskExecuteType": "BATCH",
            "isCache": "NO",
            "taskParams": {
                "localParams": [],
                "resourceList": [],
                "startupScript": "seatunnel.sh",
                "useCustom": True,
                "rawScript": hocon,
                "deployMode": "local",
                "others": "",
            },
            "flag": "YES",
            "taskPriority": "MEDIUM",
            "workerGroup": "default",
            "failRetryTimes": 0,
            "failRetryInterval": 1,
            "timeoutFlag": "CLOSE",
            "timeoutNotifyStrategy": "WARN",
            "timeout": 0,
            "delayTime": 0,
            "environmentCode": env_code,
        }
    ]
    rels = [
        {
            "name": "",
            "preTaskCode": 0,
            "preTaskVersion": 0,
            "postTaskCode": t_code,
            "postTaskVersion": 1,
            "conditionType": "NONE",
            "conditionParams": "{}",
        }
    ]
    locs = [{"taskCode": t_code, "x": 150, "y": 120}]
    gparams = global_params or []

    wf_name = f"{run_label}_{int(time.time()*1000)}"
    wf_res = http_req(
        "POST",
        f"/projects/{project_code}/process-definition",
        {
            "name": wf_name,
            "description": run_label,
            "tenantCode": "default",
            "executionType": "PARALLEL",
            "timeout": 0,
            "globalParams": json.dumps(gparams),
            "taskDefinitionJson": json.dumps(task_defs),
            "taskRelationJson": json.dumps(rels),
            "locations": json.dumps(locs),
        },
        headers=headers,
    )
    assert wf_res["code"] == 0, f"Create workflow failed: {wf_res}"
    wf_code = wf_res["data"]["code"]

    rel_res = http_req(
        "POST",
        f"/projects/{project_code}/process-definition/{wf_code}/release",
        {"name": wf_name, "releaseState": "ONLINE"},
        headers=headers,
    )
    assert rel_res["code"] == 0, f"Release workflow failed: {rel_res}"

    out_dir = LOGS_DIR / check_dir_name
    out_dir.mkdir(parents=True, exist_ok=True)
    hocon_path = out_dir / f"{run_label}.conf"
    hocon_path.write_text(hocon, encoding="utf-8")

    return execute_workflow(headers, project_code, wf_code, check_dir_name, run_label, start_params=start_params, timeout=timeout)


def execute_workflow(headers, project_code, wf_code, check_dir_name, run_label, start_params=None, timeout=180):
    before = http_req(
        "GET",
        f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
        headers=headers,
    )
    seen_ids = {item["id"] for item in (before.get("data") or {}).get("totalList", [])}

    payload = {
        "processDefinitionCode": wf_code,
        "scheduleTime": "",
        "failureStrategy": "END",
        "warningType": "NONE",
        "warningGroupId": "0",
        "execType": "START_PROCESS",
        "runMode": "RUN_MODE_SERIAL",
        "processInstancePriority": "MEDIUM",
        "workerGroup": "default",
        "tenantCode": "default",
        "dryRun": "0",
    }
    if start_params:
        payload["startParams"] = json.dumps(start_params)

    start_res = http_req(
        "POST",
        f"/projects/{project_code}/executors/start-process-instance",
        payload,
        headers=headers,
    )
    assert start_res["code"] == 0, f"Start workflow failed: {start_res}"

    inst_id = None
    for _ in range(30):
        time.sleep(1)
        lst = http_req(
            "GET",
            f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
            headers=headers,
        )
        items = (lst.get("data") or {}).get("totalList", [])
        new_items = [i for i in items if i["id"] not in seen_ids]
        if new_items:
            inst_id = new_items[0]["id"]
            break
    if inst_id is None:
        raise RuntimeError(f"Process instance did not appear for wf_code={wf_code}")

    t0 = time.time()
    state = None
    while time.time() - t0 < timeout:
        res = http_req("GET", f"/projects/{project_code}/process-instances/{inst_id}", headers=headers)
        state = res["data"]["state"]
        if state in ("SUCCESS", "FAILURE", "STOP", "NEED_FAULT_TOLERANCE"):
            break
        time.sleep(2)
    else:
        raise TimeoutError(f"Process instance {inst_id} timed out after {timeout}s")

    elapsed = round(time.time() - t0, 1)
    tasks_res = http_req("GET", f"/projects/{project_code}/process-instances/{inst_id}/tasks", headers=headers)
    out_dir = LOGS_DIR / check_dir_name
    out_dir.mkdir(parents=True, exist_ok=True)

    task_results = []
    for t in tasks_res["data"]["taskList"]:
        tid = t["id"]
        tname = t["name"]
        tstate = t["state"]
        full_log, pages, total_lines = fetch_full_task_log(headers, tid)
        log_path = out_dir / f"{run_label}_{tname}_inst{inst_id}_task{tid}.log"
        log_path.write_text(full_log, encoding="utf-8")
        leaked = [s for s in ALL_SECRETS if s in full_log]
        task_results.append({
            "task_id": tid,
            "task_name": tname,
            "state": tstate,
            "pages": pages,
            "lines": total_lines,
            "log_path": str(log_path),
            "leaked_secrets": leaked,
            "log_text": full_log,
        })
        print(
            f"[{tstate}] {run_label} / {tname} (inst={inst_id}, task={tid}, {elapsed}s, "
            f"pages={pages}, lines={total_lines}, leaked={len(leaked)}) -> {log_path.name}"
        )

    return {
        "wf_code": wf_code,
        "inst_id": inst_id,
        "state": state,
        "elapsed": elapsed,
        "tasks": task_results,
    }
