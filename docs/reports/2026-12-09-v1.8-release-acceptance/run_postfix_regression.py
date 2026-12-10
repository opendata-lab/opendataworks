"""v1.8.0 post-fix regression (PRs #572-#575) on the upgraded acceptance portal.

Run after the portal images are switched to the post-fix main build.
Steps (portal UI unless noted):
  R1  Data Studio permission denied shows the database's raw message (#574)
  R2  MCP odw_query_readonly permission denied carries the raw message (#574, API/MCP)
  R3  Data Studio DDL tab 刷新 picks up an out-of-band column change (#573)
  R4  Widget site id comes from ODW_DATAAGENT_WEBSITE_ID (#575): custom site saves agent id
      and the embedded 智能问数 / floating assistant load without 403
  R5  Doris audit access sync no longer fails with 缺少认证主体 (#572, backend log)
Usage: python run_postfix_regression.py r1|r2|r3|r4|r5
"""
import copy
import json
import os
import secrets
import subprocess
import sys
import urllib.error
import urllib.request
from http.cookies import SimpleCookie

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from run_release_acceptance import (  # noqa: E402
    PORTAL_URL, get_observed_toasts, install_toast_observer, load_state, log, portal_login,
    reset_toast_observer, save_state, select_el_option, shot, sync_playwright,
)

MCP_URL = os.environ.get("MCP_URL", "http://127.0.0.1:18182/api/mcp/")
DA_URL = os.environ.get("DATAAGENT_URL", "http://127.0.0.1:8902")
DA_CONTAINER = "dataagent-backend-eval"
SITE_ID = "odw-acc-rel-portal"
DA_ADMIN = "odw_acc_rel_da_admin"
SVC = "odw_acc_rel_svc"
REL_MYSQL = ["docker", "exec", "odw-acc-rel-mysql", "sh", "-c"]


def rel_mysql(sql: str) -> str:
    out = subprocess.run(REL_MYSQL + [f'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e "{sql}"'],
                         capture_output=True, text=True, check=True)
    return out.stdout.strip()


def new_page(p):
    browser = p.chromium.launch(headless=True)
    ctx = browser.new_context(viewport={"width": 1600, "height": 900})
    page = ctx.new_page()
    page.set_default_timeout(25000)
    return browser, page


def open_query(page, source: str, db: str, sql: str):
    page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
    page.wait_for_timeout(1000)
    if page.locator(".workspace-tabs .el-tabs__new-tab").count() > 0:
        page.locator(".workspace-tabs .el-tabs__new-tab").first.click()
    else:
        page.locator("button:has-text('新建 SQL 查询')").first.click()
    page.wait_for_timeout(800)
    page.locator(".query-select--source:visible").last.click()
    page.wait_for_timeout(300)
    select_el_option(page, source)
    page.wait_for_timeout(800)
    page.locator(".query-select--db:visible").last.click()
    page.wait_for_timeout(300)
    select_el_option(page, db)
    page.wait_for_timeout(400)
    page.locator(".cm-content:visible").last.click()
    page.keyboard.insert_text(sql)


def run_r1():
    state = load_state()
    with sync_playwright() as p:
        browser, page = new_page(p)
        portal_login(page)
        install_toast_observer(page)
        results = {}
        for key, sql in [
            ("select_denied", "SELECT user FROM mysql.user LIMIT 1"),
            ("insert_denied", "INSERT INTO odw_acc_rel_mysqldb.orders (order_id, biz_date, city, amount) VALUES (9999, '2026-12-09', 'X', 1)"),
        ]:
            open_query(page, "rel_mysql_readded", "odw_acc_rel_mysqldb", sql)
            reset_toast_observer(page)
            page.locator(".query-topbar__actions button:has-text('执行'):visible").last.click()
            page.wait_for_timeout(800)
            risk = page.get_by_role("dialog").filter(has_text="高风险 SQL 强确认")
            if key == "insert_denied":
                risk.wait_for(state="visible", timeout=10000)
                risk.locator("input").fill("odw_acc_rel_mysqldb.orders")
                risk.locator("button:has-text('确认执行')").click()
            page.wait_for_timeout(2500)
            cell = page.get_by_text("没有权限", exact=False).filter(visible=True)
            msg = cell.last.inner_text().strip() if cell.count() else ""
            toasts = [t for t in get_observed_toasts(page) if t["type"] == "error"]
            results[key] = {"message": msg, "error_toasts": len(toasts)}
            log(f"R1 {key}: {results[key]}")
            shot(page, f"20-r1-{key}.png")
            assert msg.startswith("没有权限：") and "command denied" in msg, msg
            assert "（请联系数据源管理员授权）" in msg, msg
            assert len(toasts) <= 1
        state["r1"] = results
        save_state(state)
        browser.close()
    log("R1 PASS")


def mcp_request(token, payload, sid=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
               "Authorization": f"Bearer {token}"}
    if sid:
        headers["Mcp-Session-Id"] = sid
    req = urllib.request.Request(MCP_URL, data=json.dumps(payload).encode(), headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            body = resp.read().decode()
            sid = resp.headers.get("Mcp-Session-Id") or sid
            status = resp.status
    except urllib.error.HTTPError as exc:
        return exc.code, sid, exc.read().decode()
    events = [json.loads(line[5:]) for line in body.splitlines() if line.startswith("data:") and line[5:].strip()]
    return status, sid, events[-1] if events else json.loads(body)


def run_r2():
    state = load_state()
    with sync_playwright() as p:
        browser, page = new_page(p)
        portal_login(page)
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="服务账号").click()
        page.wait_for_timeout(600)
        if page.locator("tr", has_text=SVC).count() == 0:
            page.locator('[data-testid="new-user-btn"]').click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.locator('input[aria-label="账号名称"]').fill(SVC)
            dlg.locator('textarea[aria-label="服务账号用途"]').fill("v1.8 post-fix MCP regression")
            dlg.locator("button:has-text('确定'), button:has-text('保存'), button:has-text('创建')").last.click()
            page.wait_for_selector(f"tr:has-text('{SVC}')")
            page.wait_for_timeout(600)
        if page.locator(".el-dialog:visible", has_text="管理 Token").count() == 0:
            page.locator("tr", has_text=SVC).first.locator("button:has-text('管理 Token')").click()
        tok = page.locator(".el-dialog:visible", has_text="管理 Token").last
        tok.wait_for(state="visible")
        tok.locator('input[aria-label="Token名称"]').fill("postfix-" + secrets.token_hex(3))
        tok.locator("button:has-text('创建 Token')").click()
        tok.locator('[data-testid="token-reveal"]').wait_for(state="visible")
        token = tok.locator('[data-testid="token-reveal"] textarea').input_value().strip()
        tok.locator("button:has-text('我已保存')").click()
        page.wait_for_timeout(200)
        tok.locator("button:has-text('关闭')").click()
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.locator("tr", has_text="rel_mysql_readded").first.locator('[data-testid="open-permissions-btn"]').click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible")
        page.wait_for_timeout(600)
        if drawer.locator("tr", has_text=SVC).count() == 0:
            drawer.locator('[data-testid="authorize-agent-btn"]').click()
            auth = page.locator(".el-dialog:visible", has_text="授权成员").last
            page.wait_for_timeout(300)
            auth.locator(".el-select").first.click()
            page.wait_for_timeout(300)
            select_el_option(page, SVC)
            auth.locator("label.role-check-item", has_text="rel_mysql_ro").locator('input[type="checkbox"]').check()
            auth.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
        shot(page, "21-r2-svc-authorized.png")
        browser.close()

    st, sid, _ = mcp_request(token, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
        "protocolVersion": "2025-03-26", "capabilities": {}, "clientInfo": {"name": "odw-acc-rel", "version": "1"}}})
    assert st == 200, st
    out = {}
    for rid, key, sql in [(2, "allowed", "SELECT order_id FROM odw_acc_rel_mysqldb.orders ORDER BY order_id"),
                          (3, "denied", "SELECT user FROM mysql.user LIMIT 1")]:
        st, sid, body = mcp_request(token, {"jsonrpc": "2.0", "id": rid, "method": "tools/call", "params": {
            "name": "odw_query_readonly",
            "arguments": {"database": "odw_acc_rel_mysqldb", "preferredEngine": "mysql", "sql": sql}}}, sid)
        text = json.dumps(body, ensure_ascii=False)
        out[key] = {"status": st, "body": text[:600]}
        log(f"R2 {key}: {st} {text[:400]}")
    assert "1001" in out["allowed"]["body"]
    assert "没有权限：" in out["denied"]["body"] and "command denied" in out["denied"]["body"]
    state = load_state()
    state["r2"] = out
    save_state(state)
    log("R2 PASS")


def run_r3():
    if rel_mysql("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='odw_acc_rel_mysqldb' AND table_name='orders' AND column_name='r3_note'") != "0":
        rel_mysql("ALTER TABLE odw_acc_rel_mysqldb.orders DROP COLUMN r3_note")
    with sync_playwright() as p:
        browser, page = new_page(p)
        portal_login(page)
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1000)
        for name in ["rel_mysql_readded", "odw_acc_rel_mysqldb", "表"]:
            page.locator(".el-tree-node__content", has_text=name).first.locator(".el-tree-node__expand-icon").click()
            page.wait_for_timeout(1500)
        page.locator(".el-tree-node__content", has_text="orders").first.click()
        page.wait_for_timeout(1500)
        page.locator(".el-tabs__item", has_text="DDL").first.click()
        page.wait_for_timeout(1500)
        ddl = page.locator(".ddl-content").first
        before = ddl.inner_text()
        assert "r3_note" not in before
        rel_mysql("ALTER TABLE odw_acc_rel_mysqldb.orders ADD COLUMN r3_note VARCHAR(20) COMMENT 'r3'")
        page.locator('[data-test="action-refresh-ddl"]').click()
        page.wait_for_timeout(2000)
        after = page.locator(".ddl-content").first.inner_text()
        shot(page, "22-r3-ddl-refreshed.png")
        log(f"R3 DDL after refresh contains r3_note: {'r3_note' in after}")
        assert "r3_note" in after
        browser.close()
    rel_mysql("ALTER TABLE odw_acc_rel_mysqldb.orders DROP COLUMN r3_note")
    state = load_state()
    state["r3"] = "PASS"
    save_state(state)
    log("R3 PASS")


def da_request(path, method="GET", body=None, cookie=""):
    headers = {"Accept": "application/json"}
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode()
    if cookie:
        headers["Cookie"] = f"da_session={cookie}"
    req = urllib.request.Request(f"{DA_URL}{path}", data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode() or "null")


def da_login():
    pw = "OdwAccRel!" + secrets.token_hex(8)
    subprocess.run(["docker", "exec", DA_CONTAINER, "python", "-m", "core.accounts", "create-user",
                    "--username", DA_ADMIN, "--password", pw, "--admin"], check=True, capture_output=True)
    req = urllib.request.Request(f"{DA_URL}/api/v1/nl2sql/auth/login",
                                 data=json.dumps({"username": DA_ADMIN, "password": pw}).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=30) as resp:
        sc = SimpleCookie()
        for h in resp.headers.get_all("Set-Cookie") or []:
            sc.load(h)
    return sc["da_session"].value


def run_r4():
    """Requires the backend restarted with ODW_DATAAGENT_WEBSITE_ID=odw-acc-rel-portal."""
    session = da_login()
    settings = da_request("/api/v1/nl2sql-admin/settings", cookie=session)
    settings = settings.get("data", settings)
    orig = copy.deepcopy(settings.get("widget_allowed_sites") or [])
    state = load_state()
    state["r4_orig_sites"] = orig
    save_state(state)
    sites = [s for s in copy.deepcopy(orig) if s.get("website_id") != SITE_ID]
    sites.append({"website_id": SITE_ID, "allowed_origins": [PORTAL_URL], "project_name": "ODW Acc Rel",
                  "project_color": "#3B82F6", "allow_anonymous": False})
    da_request("/api/v1/nl2sql-admin/settings", "PUT", {"widget_allowed_sites": sites}, session)
    try:
        with sync_playwright() as p:
            browser, page = new_page(p)
            bad = []
            page.on("response", lambda r: bad.append(f"{r.status} {r.url}") if r.status in (401, 403) and "/nl2sql" in r.url or (r.status == 403 and "dataagent" in r.url) else None)
            portal_login(page)
            install_toast_observer(page)
            page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
            page.wait_for_timeout(800)
            settings_api = page.evaluate("() => fetch('/api/v1/settings/agent', {credentials: 'include'}).then(r => r.json())")
            log(f"R4 GET /v1/settings/agent: {settings_api}")
            assert (settings_api.get("data") or {}).get("widgetSiteId") == SITE_ID
            meta_input = page.get_by_placeholder("请输入智能元数据助手 ID", exact=False)
            meta_input.fill("agent_default")
            save = page.locator("button:has-text('保存'):visible").last
            reset_toast_observer(page)
            save.click()
            page.wait_for_timeout(2500)
            saved = page.evaluate("() => fetch('/api/v1/settings/agent', {credentials: 'include'}).then(r => r.json())")
            log(f"R4 after save: {saved}")
            assert (saved.get("data") or {}).get("metadataAgentId") == "agent_default"
            toasts = get_observed_toasts(page)
            log(f"R4 save agent settings toasts: {toasts}")
            assert not [t for t in toasts if t["type"] == "error"], toasts
            shot(page, "23a-r4-agent-settings-saved-custom-site.png")
            page.goto(f"{PORTAL_URL}/intelligent-query", wait_until="networkidle")
            page.wait_for_timeout(6000)
            embed_err = page.locator(".dataagent-embed-error")
            err_text = embed_err.inner_text() if embed_err.count() else ""
            shot(page, "23b-r4-intelligent-query-custom-site.png")
            sent = page.evaluate("() => performance.getEntriesByType('resource').map(e => e.name).filter(n => n.includes('nl2sql') || n.includes('dataagent')).slice(-10)")
            log(f"R4 embed_err={err_text!r} denied={bad} resources={sent}")
            assert not err_text and not bad, (err_text, bad)
            page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
            page.wait_for_timeout(800)
            page.get_by_placeholder("请输入智能元数据助手 ID", exact=False).fill("")
            page.locator("button:has-text('保存'):visible").last.click()
            page.wait_for_timeout(1500)
            state = load_state()
            state["r4"] = {"widgetSiteId": SITE_ID, "embed_err": err_text, "denied": bad}
            save_state(state)
            browser.close()
    finally:
        da_request("/api/v1/nl2sql-admin/settings", "PUT", {"widget_allowed_sites": orig}, session)
        log("R4 restored DataAgent widget_allowed_sites")
    log("R4 PASS")


def run_r5():
    logs = subprocess.run(["docker", "logs", "--since", os.environ.get("SINCE", "15m"), "odw-acc-rel-portal-backend"],
                          capture_output=True, text=True).stdout + subprocess.run(
        ["docker", "logs", "--since", os.environ.get("SINCE", "15m"), "odw-acc-rel-portal-backend"],
        capture_output=True, text=True).stderr
    audit = [line for line in logs.splitlines() if "DorisAuditAccessSync" in line or "audit access" in line.lower()]
    for line in audit[-5:]:
        log("R5 " + line[:300])
    assert not [line for line in audit if "缺少认证主体" in line]
    state = load_state()
    state["r5_audit_lines"] = [line[:300] for line in audit[-5:]]
    save_state(state)
    log("R5 PASS (no 缺少认证主体)")


if __name__ == "__main__":
    {"r1": run_r1, "r2": run_r2, "r3": run_r3, "r4": run_r4, "r5": run_r5}[sys.argv[1]]()
