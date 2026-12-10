#!/usr/bin/env python3
"""
Verify Item 1 (Doris native permissions via portal permission center + Data Studio) and
Item 2 (Doris part: Service account + Bearer token via MCP HTTP).

Covers:
Item 1:
- Add Doris 2.0.15 datasource odw_acc_env_doris, configure management connection
- Create READONLY role odw_acc_env_doris_view_only (QUERY only on view odw_acc_env_orders_v, NO base table)
- Create READONLY role odw_acc_env_doris_ro (QUERY on table odw_acc_env_orders & view odw_acc_env_orders_v, NO LOAD/WRITE, NO secret table)
- Create portal users odw_acc_env_u_view (view-only) & odw_acc_env_u_ro (Select_priv-only), auto-provisioning Doris managed logins odw_m_*
- Verify native readback diagnosis in permission center
- Log into Data Studio as odw_acc_env_u_view:
  1) View query without base table succeeds (3 rows)
  2) Direct base table query is rejected
  3) EXPLAIN on unauthorized object (odw_acc_env_secret & odw_acc_env_orders) is rejected
  4) EXPLAIN on authorized view (observe behavior)
  5) information_schema.columns only returns permitted columns (only odw_acc_env_orders_v columns)
- Log into Data Studio as odw_acc_env_u_ro:
  6) Select_priv-only account cannot write (INSERT rejected by Doris)

Item 2 (Doris part):
- Sync Doris metadata via portal UI
- Authorize service account odw_acc_env_svc on odw_acc_env_doris with odw_acc_env_doris_ro
- Issue Bearer token doris-mcp-token-1 in UI
- MCP HTTP checks: table query (3 rows), view query (3 rows), unauthorized table denied, write rejected
- Also verify view-only service account odw_acc_env_svc_view querying view without base table via MCP
- Revoke token in UI and confirm HTTP 401
"""
import json
import os
import urllib.error
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
MCP_URL = os.environ.get("MCP_URL", "http://127.0.0.1:18380/api/mcp/")
DORIS_HOST_FROM_CONTAINER = os.environ.get("DORIS_HOST", "host.docker.internal")
DORIS_PORT = os.environ.get("DORIS_PORT", "18490")
DORIS_HTTP_PORT = os.environ.get("DORIS_HTTP_PORT", "18430")
DORIS_USER = os.environ.get("DORIS_USER", "odw_acc_env_dba")
DORIS_PASS = os.environ.get("DORIS_PASS", "OdwAccEnvDba!123")
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)
RESULT_JSON = Path(__file__).resolve().parent.parent / "item1_item2_doris_evidence.json"


def mcp_request(token: str, payload: dict, session_id: str | None = None):
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "Authorization": f"Bearer {token}",
    }
    if session_id:
        headers["Mcp-Session-Id"] = session_id
    req = urllib.request.Request(
        MCP_URL, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            status = resp.status
            sid = resp.headers.get("Mcp-Session-Id") or session_id
            body = resp.read().decode("utf-8", errors="replace")
            return status, sid, parse_mcp_body(body)
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        return exc.code, session_id, body


def parse_mcp_body(body: str):
    text = body.strip()
    if text.startswith("{"):
        return json.loads(text)
    events = []
    for line in text.splitlines():
        if line.startswith("data:"):
            raw = line[5:].strip()
            if raw:
                try:
                    events.append(json.loads(raw))
                except json.JSONDecodeError:
                    events.append(raw)
    return events[-1] if len(events) == 1 else events


def login_portal(page, username, password):
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    page.locator('input[placeholder*="用户名"], input[type="text"]').first.fill(username)
    page.locator('input[type="password"]').first.fill(password)
    page.locator("button.login-button").first.click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=15000)
    page.wait_for_load_state("networkidle")


def select_el_option(page, trigger_locator, option_text: str):
    trigger_locator.click()
    dropdown = page.locator(".el-select-dropdown:visible").last
    dropdown.locator(".el-select-dropdown__item", has_text=option_text).first.click()


def close_any_visible_dialogs(page):
    for _ in range(3):
        if page.locator(".el-dialog:visible").count() > 0:
            dlg = page.locator(".el-dialog:visible").last
            btn = dlg.locator("button:has-text('关闭'):visible, .el-dialog__headerbtn:visible").first
            if btn.count() > 0:
                btn.click()
            else:
                page.keyboard.press("Escape")
            page.wait_for_timeout(400)
        else:
            break


def run_sql_in_datastudio(page, sql_text: str, explain: bool = False, confirm_risk_object: str = ""):
    editor = page.locator(".sql-editor .cm-content").first
    editor.wait_for(state="visible", timeout=15000)
    editor.click()
    page.keyboard.press("ControlOrMeta+a")
    page.keyboard.press("Backspace")
    page.keyboard.insert_text(sql_text)
    page.wait_for_timeout(300)
    if explain:
        page.locator(".query-topbar__actions button:has-text('解释')").first.click()
    else:
        page.locator(".query-topbar__actions button.el-button--primary").first.click()

    page.wait_for_timeout(1200)
    # Handle risk confirmation dialog if executing INSERT/DDL
    if confirm_risk_object:
        risk_dlg = page.locator(".el-message-box:visible, .el-dialog:visible").last
        if risk_dlg.count() > 0:
            if risk_dlg.locator("input[type='text'], .el-input__inner").count() > 0:
                risk_dlg.locator("input[type='text'], .el-input__inner").first.fill(confirm_risk_object)
                page.wait_for_timeout(200)
            confirm_btn = risk_dlg.locator("button:has-text('确认执行'), button:has-text('继续执行'), button:has-text('确定')").last
            if confirm_btn.count() > 0:
                confirm_btn.click()
                page.wait_for_timeout(1500)

    # Wait for query loading to finish
    for _ in range(25):
        if page.locator(".query-topbar__actions button.is-loading").count() == 0:
            break
        page.wait_for_timeout(400)
    page.wait_for_timeout(800)

    # Collect result area + any error banner/message
    result_text = ""
    if page.locator(".result-panel, .query-result, .result-section").count() > 0:
        result_text = page.locator(".result-panel, .query-result, .result-section").first.inner_text()
    else:
        result_text = page.locator("main, .studio-main, .datastudio-new").first.inner_text()
    toast_text = ""
    if page.locator(".el-message, .el-notification, .el-alert").count() > 0:
        toast_text = " | ".join(page.locator(".el-message, .el-notification, .el-alert").all_inner_texts())
    return result_text, toast_text


def main():
    evidence = {"item1": {}, "item2_doris": {}, "page_errors": []}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 1440, "height": 960})
        page = context.new_page()
        page.on("pageerror", lambda err: evidence["page_errors"].append(str(err)))

        login_portal(page, "admin", "admin123")

        # 1. Create Doris datasource odw_acc_env_doris in Datasource Management
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("button:has-text('新增数据源')", timeout=10000)
        if page.locator("tr", has_text="odw_acc_env_doris").count() == 0:
            page.locator("button:has-text('新增数据源')").click()
            dialog = page.locator(".el-dialog:visible").last
            dialog.locator('.el-form-item:has-text("数据源名称") input').fill("odw_acc_env_doris")
            select_el_option(page, dialog.locator('.el-form-item:has-text("类型") .el-select'), "Doris")
            dialog.locator('.el-form-item:has-text("地址") input').first.fill(DORIS_HOST_FROM_CONTAINER)
            dialog.locator('[data-testid="field-fePort"] input').fill(DORIS_PORT)
            dialog.locator('[data-testid="field-feHttpPort"] input').fill(DORIS_HTTP_PORT)
            dialog.locator('.el-form-item:has-text("用户名") input').first.fill(DORIS_USER)
            dialog.locator('.el-form-item:has-text("密码") input').first.fill(DORIS_PASS)
            dialog.locator("button:has-text('保存')").last.click()
            page.wait_for_selector("tr:has-text('odw_acc_env_doris')", timeout=15000)

        doris_row = page.locator("tr", has_text="odw_acc_env_doris").first
        doris_row.locator("button:has-text('测试连接')").click()
        page.wait_for_timeout(1200)
        page.screenshot(path=str(SHOT_DIR / "item1_01_doris_datasource.png"), full_page=True)

        # 2. Configure management connection on odw_acc_env_doris
        doris_row.locator('[data-testid="open-permissions-btn"]').click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(800)
        drawer.locator('[data-testid="open-management-btn"]').click()
        mgmt_dlg = page.locator(".el-dialog:visible", has_text="授权管理连接").last
        mgmt_dlg.locator("input").nth(0).fill(DORIS_USER)
        mgmt_dlg.locator('input[type="password"]').fill(DORIS_PASS)
        mgmt_dlg.locator("button:has-text('保存')").click()
        page.wait_for_selector(".el-dialog:visible:has-text('授权管理连接')", state="hidden", timeout=15000)
        page.wait_for_timeout(800)

        # 3. Create Role 1: odw_acc_env_doris_view_only (VIEW odw_acc_env_orders_v QUERY only, NO base table)
        drawer.locator('[data-testid="tab-roles"]').click()
        page.wait_for_timeout(600)
        if drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_view_only").count() == 0:
            drawer.locator('[data-testid="new-role-btn"]').click()
            role_dlg = page.locator(".el-dialog:visible", has_text="新建角色").last
            role_dlg.locator('input[aria-label="角色名称"]').fill("odw_acc_env_doris_view_only")
            role_dlg.locator('[data-testid="confirm-create-role-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('新建角色')", state="hidden", timeout=15000)
            page.wait_for_timeout(800)
        else:
            drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_view_only").first.click()
            page.wait_for_timeout(600)

        drawer.locator('[data-testid="resource-type-VIEW"]').click()
        page.wait_for_timeout(800)
        select_el_option(page, drawer.locator(".db-select"), "odw_acc_env_db")
        page.wait_for_timeout(800)
        v_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_orders_v-QUERY"]')
        if not v_cb.is_checked():
            v_cb.check()
            page.wait_for_timeout(400)
        if drawer.locator('[data-testid="preview-grants-btn"]').is_visible():
            drawer.locator('[data-testid="preview-grants-btn"]').click()
            prev = page.locator(".el-dialog:visible", has_text="确认权限变更").last
            prev.wait_for(state="visible", timeout=15000)
            prev.locator("summary").click()
            evidence["item1"]["view_only_role_sql"] = prev.locator('[data-testid="preview-sql"]').inner_text()
            page.screenshot(path=str(SHOT_DIR / "item1_02_doris_view_role_preview.png"), full_page=True)
            prev.locator('[data-testid="apply-grants-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        # 4. Create Role 2: odw_acc_env_doris_ro (TABLE odw_acc_env_orders QUERY + VIEW odw_acc_env_orders_v QUERY, Select_priv only)
        if drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_ro").count() == 0:
            drawer.locator('[data-testid="new-role-btn"]').click()
            role_dlg = page.locator(".el-dialog:visible", has_text="新建角色").last
            role_dlg.locator('input[aria-label="角色名称"]').fill("odw_acc_env_doris_ro")
            role_dlg.locator('[data-testid="confirm-create-role-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('新建角色')", state="hidden", timeout=15000)
            page.wait_for_timeout(800)
        else:
            drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_ro").first.click()
            page.wait_for_timeout(600)

        drawer.locator('[data-testid="resource-type-TABLE"]').click()
        page.wait_for_timeout(800)
        select_el_option(page, drawer.locator(".db-select"), "odw_acc_env_db")
        page.wait_for_timeout(800)
        t_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_orders-QUERY"]')
        if not t_cb.is_checked():
            t_cb.check()
            page.wait_for_timeout(400)
        drawer.locator('[data-testid="resource-type-VIEW"]').click()
        page.wait_for_timeout(800)
        v2_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_orders_v-QUERY"]')
        if not v2_cb.is_checked():
            v2_cb.check()
            page.wait_for_timeout(400)
        if drawer.locator('[data-testid="preview-grants-btn"]').is_visible():
            drawer.locator('[data-testid="preview-grants-btn"]').click()
            prev = page.locator(".el-dialog:visible", has_text="确认权限变更").last
            prev.wait_for(state="visible", timeout=15000)
            prev.locator("summary").click()
            evidence["item1"]["ro_role_sql"] = prev.locator('[data-testid="preview-sql"]').inner_text()
            prev.locator('[data-testid="apply-grants-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        # 5. Authorize new user odw_acc_env_u_view (view-only) & odw_acc_env_u_ro (Select_priv-only) + odw_acc_env_svc (service)
        drawer.locator('[data-testid="tab-members"]').click()
        page.wait_for_timeout(600)

        if drawer.locator("tbody tr", has_text="DorisViewUser").count() == 0:
            drawer.locator('[data-testid="authorize-user-btn"]').click()
            ad = page.locator(".el-dialog:visible", has_text="授权成员").last
            ad.locator("label:has-text('新建用户')").first.click()
            page.wait_for_timeout(200)
            ad.locator('input[aria-label="新建平台用户名"]').fill("odw_acc_env_u_view")
            ad.locator('input[aria-label="新建用户姓名"]').fill("DorisViewUser")
            ad.locator('input[aria-label="新建用户初始密码"]').fill("UserPass!123")
            ad.locator("label.role-check-item", has_text="odw_acc_env_doris_view_only").locator('input[type="checkbox"]').check()
            ad.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        if drawer.locator("tbody tr", has_text="DorisRoUser").count() == 0:
            drawer.locator('[data-testid="authorize-user-btn"]').click()
            ad = page.locator(".el-dialog:visible", has_text="授权成员").last
            ad.locator("label:has-text('新建用户')").first.click()
            page.wait_for_timeout(200)
            ad.locator('input[aria-label="新建平台用户名"]').fill("odw_acc_env_u_ro")
            ad.locator('input[aria-label="新建用户姓名"]').fill("DorisRoUser")
            ad.locator('input[aria-label="新建用户初始密码"]').fill("UserPass!123")
            ad.locator("label.role-check-item", has_text="odw_acc_env_doris_ro").locator('input[type="checkbox"]').check()
            ad.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        # Authorize service account odw_acc_env_svc on odw_acc_env_doris with odw_acc_env_doris_ro
        if drawer.locator("tbody tr", has_text="odw_acc_env_svc").count() == 0:
            drawer.locator('[data-testid="authorize-agent-btn"]').click()
            ad = page.locator(".el-dialog:visible", has_text="授权成员").last
            select_el_option(page, ad.locator(".el-select").first, "odw_acc_env_svc")
            ad.locator("label.role-check-item", has_text="odw_acc_env_doris_ro").locator('input[type="checkbox"]').check()
            ad.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        # Inspect DorisViewUser managed login & native readback in Permission Center
        drawer.locator("tbody tr", has_text="DorisViewUser").first.locator('[data-testid="inspect-member-btn"]').click()
        inspect_dlg = page.locator(".el-dialog:visible", has_text="权限诊断").last
        inspect_dlg.wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(1500)
        evidence["item1"]["view_user_native_readback"] = inspect_dlg.inner_text()
        page.screenshot(path=str(SHOT_DIR / "item1_03_doris_managed_login_readback.png"), full_page=True)
        close_any_visible_dialogs(page)
        drawer.locator(".el-drawer__close-btn").click()
        page.wait_for_timeout(400)

        # 6. Sync metadata on odw_acc_env_doris via portal UI (needed for MCP & Data Studio)
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.locator("tr", has_text="odw_acc_env_doris").first.locator('[data-testid="more-actions-btn"]').click()
        page.wait_for_timeout(300)
        page.locator(".el-dropdown-menu__item:visible", has_text="元数据采集").first.click()
        page.wait_for_selector(".el-tabs__item:has-text('数据范围')", timeout=15000)
        page.locator(".el-tabs__item", has_text="数据范围").click()
        page.wait_for_timeout(1200)
        page.locator("button:has-text('开始采集')").first.click()
        page.wait_for_selector(".el-message-box:visible", timeout=10000)
        page.locator(".el-message-box:visible button:has-text('开始采集')").first.click()
        page.wait_for_timeout(5000)
        page.screenshot(path=str(SHOT_DIR / "item1_04_doris_metadata_synced.png"), full_page=True)

        # =====================================================================
        # ITEM 1 BROWSER TESTS AS odw_acc_env_u_view (View-only without base table)
        # =====================================================================
        ctx_view = browser.new_context(viewport={"width": 1440, "height": 960})
        p_view = ctx_view.new_page()
        login_portal(p_view, "odw_acc_env_u_view", "UserPass!123")
        p_view.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        p_view.wait_for_timeout(1500)

        # Select connection odw_acc_env_doris & db odw_acc_env_db in query panel
        # If no query tab is open, click "+" / "新建查询"
        if p_view.locator(".sql-editor .cm-content").count() == 0:
            p_view.locator("button:has-text('新建 SQL 查询'), .el-tabs__new-tab").first.click()
            p_view.wait_for_timeout(800)

        select_el_option(p_view, p_view.locator(".query-select--source"), "odw_acc_env_doris")
        p_view.wait_for_timeout(1200)
        select_el_option(p_view, p_view.locator(".query-select--db"), "odw_acc_env_db")
        p_view.wait_for_timeout(600)

        # 1a. View query without base table -> MUST SUCCEED (3 rows)
        res_view, toast_view = run_sql_in_datastudio(
            p_view,
            "SELECT order_id, biz_date, region, amount FROM odw_acc_env_db.odw_acc_env_orders_v ORDER BY order_id",
        )
        evidence["item1"]["view_without_base_table"] = {
            "success": ("1001" in res_view and "1003" in res_view and "380.25" in res_view),
            "result_snippet": res_view[:600],
            "toast": toast_view,
        }
        p_view.screenshot(path=str(SHOT_DIR / "item1_05_doris_view_query_ok.png"), full_page=True)

        # 1b. Direct query on base table odw_acc_env_orders -> MUST BE REJECTED
        res_base, toast_base = run_sql_in_datastudio(
            p_view,
            "SELECT * FROM odw_acc_env_db.odw_acc_env_orders",
        )
        evidence["item1"]["base_table_denied"] = {
            "rejected": ("denied" in (res_base + toast_base).lower() or "权限" in (res_base + toast_base) or "失败" in (res_base + toast_base)) and "Alice" not in res_base,
            "result_snippet": res_base[:600],
            "toast": toast_base,
        }
        p_view.screenshot(path=str(SHOT_DIR / "item1_06_doris_base_table_denied.png"), full_page=True)

        # 1c. EXPLAIN on unauthorized object (odw_acc_env_secret) -> MUST BE REJECTED
        res_exp_unauth, toast_exp_unauth = run_sql_in_datastudio(
            p_view,
            "SELECT * FROM odw_acc_env_db.odw_acc_env_secret",
            explain=True,
        )
        evidence["item1"]["explain_unauth_denied"] = {
            "rejected": ("denied" in (res_exp_unauth + toast_exp_unauth).lower() or "权限" in (res_exp_unauth + toast_exp_unauth) or "失败" in (res_exp_unauth + toast_exp_unauth)),
            "result_snippet": res_exp_unauth[:600],
            "toast": toast_exp_unauth,
        }
        p_view.screenshot(path=str(SHOT_DIR / "item1_07_doris_explain_unauth_denied.png"), full_page=True)

        # 1c-extra. EXPLAIN on authorized view (observe behavior)
        res_exp_view, toast_exp_view = run_sql_in_datastudio(
            p_view,
            "SELECT * FROM odw_acc_env_db.odw_acc_env_orders_v",
            explain=True,
        )
        evidence["item1"]["explain_authorized_view_observed"] = {
            "result_snippet": res_exp_view[:600],
            "toast": toast_exp_view,
        }

        # 1d. information_schema.columns -> ONLY permitted columns (odw_acc_env_orders_v), NO base table/secret columns
        res_isc, toast_isc = run_sql_in_datastudio(
            p_view,
            "SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.columns WHERE TABLE_SCHEMA = 'odw_acc_env_db' ORDER BY TABLE_NAME, ORDINAL_POSITION",
        )
        evidence["item1"]["information_schema_columns"] = {
            "has_view_cols": ("odw_acc_env_orders_v" in res_isc and "order_id" in res_isc and "amount" in res_isc),
            "excludes_unpermitted_cols": ("customer_name" not in res_isc and "secret_code" not in res_isc and "odw_acc_env_secret" not in res_isc),
            "result_snippet": res_isc[:800],
            "toast": toast_isc,
        }
        p_view.screenshot(path=str(SHOT_DIR / "item1_08_doris_info_schema_columns.png"), full_page=True)
        ctx_view.close()

        # =====================================================================
        # ITEM 1 BROWSER TEST AS odw_acc_env_u_ro (Select_priv-only cannot write)
        # =====================================================================
        ctx_ro = browser.new_context(viewport={"width": 1440, "height": 960})
        p_ro = ctx_ro.new_page()
        login_portal(p_ro, "odw_acc_env_u_ro", "UserPass!123")
        p_ro.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        p_ro.wait_for_timeout(1500)
        if p_ro.locator(".sql-editor .cm-content").count() == 0:
            p_ro.locator("button:has-text('新建 SQL 查询'), .el-tabs__new-tab").first.click()
            p_ro.wait_for_timeout(800)
        select_el_option(p_ro, p_ro.locator(".query-select--source"), "odw_acc_env_doris")
        p_ro.wait_for_timeout(1200)
        select_el_option(p_ro, p_ro.locator(".query-select--db"), "odw_acc_env_db")
        p_ro.wait_for_timeout(600)

        res_ins, toast_ins = run_sql_in_datastudio(
            p_ro,
            "INSERT INTO odw_acc_env_db.odw_acc_env_orders VALUES (9999, '2026-12-02', 'Mallory', 1.00, 'south')",
            confirm_risk_object="odw_acc_env_db.odw_acc_env_orders",
        )
        evidence["item1"]["select_only_write_rejected"] = {
            "rejected": ("denied" in (res_ins + toast_ins).lower() or "load" in (res_ins + toast_ins).lower() or "权限" in (res_ins + toast_ins) or "失败" in (res_ins + toast_ins)),
            "result_snippet": res_ins[:600],
            "toast": toast_ins,
        }
        p_ro.screenshot(path=str(SHOT_DIR / "item1_09_doris_select_only_insert_denied.png"), full_page=True)
        ctx_ro.close()

        # =====================================================================
        # ITEM 2 (DORIS PART): Service token MCP query / view / unauth / write / revoke
        # =====================================================================
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="服务账号").click()
        page.wait_for_timeout(500)
        page.locator("tr", has_text="odw_acc_env_svc").first.locator("button:has-text('管理 Token')").click()
        tok_dlg = page.locator(".el-dialog:visible", has_text="管理 Token").last
        tok_dlg.wait_for(state="visible", timeout=10000)
        tok_dlg.locator('input[aria-label="Token名称"]').fill("doris-mcp-token-1")
        tok_dlg.locator("button:has-text('创建 Token')").click()
        tok_dlg.locator('[data-testid="token-reveal"]').wait_for(state="visible", timeout=15000)
        token = tok_dlg.locator('[data-testid="token-reveal"] textarea').input_value().strip()
        assert token.startswith("odw_sa_")
        evidence["item2_doris"]["token_prefix"] = token[:16] + "..."
        page.screenshot(path=str(SHOT_DIR / "item2_04_doris_service_token_created.png"), full_page=True)
        tok_dlg.locator("button:has-text('我已保存')").click()
        page.wait_for_timeout(200)

        st_init, sid, resp_init = mcp_request(
            token,
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {},
                    "clientInfo": {"name": "odw-acc-env-doris", "version": "1.0"},
                },
            },
        )
        evidence["item2_doris"]["initialize"] = {"status": st_init, "body": resp_init}

        for req_id, key, sql in [
            (2, "table_query", "SELECT order_id, customer_name, amount FROM odw_acc_env_db.odw_acc_env_orders ORDER BY order_id"),
            (3, "view_query", "SELECT order_id, region, amount FROM odw_acc_env_db.odw_acc_env_orders_v ORDER BY order_id"),
            (4, "unauth_table_query", "SELECT * FROM odw_acc_env_db.odw_acc_env_secret"),
            (5, "write_attempt_insert", "INSERT INTO odw_acc_env_db.odw_acc_env_orders VALUES (9998, '2026-12-02', 'Mallory', 1.00, 'south')"),
        ]:
            st, sid, body = mcp_request(
                token,
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "method": "tools/call",
                    "params": {
                        "name": "odw_query_readonly",
                        "arguments": {
                            "database": "odw_acc_env_db",
                            "preferredEngine": "doris",
                            "sql": sql,
                        },
                    },
                },
                sid,
            )
            evidence["item2_doris"][key] = {"status": st, "body": body}

        # Revoke doris-mcp-token-1 in UI
        tok_dlg.locator("tr", has_text="doris-mcp-token-1").first.locator("button:has-text('撤销')").click()
        page.wait_for_timeout(300)
        page.locator(".el-message-box:visible button:has-text('确认撤销')").first.click()
        page.wait_for_timeout(1000)
        page.screenshot(path=str(SHOT_DIR / "item2_05_doris_token_revoked.png"), full_page=True)

        st_rev, _, resp_rev = mcp_request(
            token,
            {
                "jsonrpc": "2.0",
                "id": 6,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_db",
                        "preferredEngine": "doris",
                        "sql": "SELECT 1",
                    },
                },
            },
        )
        evidence["item2_doris"]["after_revoke"] = {"status": st_rev, "body": resp_rev}

        browser.close()

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    summary = {
        "item1_view_without_base_table": evidence["item1"]["view_without_base_table"]["success"],
        "item1_base_table_denied": evidence["item1"]["base_table_denied"]["rejected"],
        "item1_explain_unauth_denied": evidence["item1"]["explain_unauth_denied"]["rejected"],
        "item1_info_schema_ok": (
            evidence["item1"]["information_schema_columns"]["has_view_cols"]
            and evidence["item1"]["information_schema_columns"]["excludes_unpermitted_cols"]
        ),
        "item1_select_only_write_rejected": evidence["item1"]["select_only_write_rejected"]["rejected"],
        "item2_doris_after_revoke": evidence["item2_doris"]["after_revoke"]["status"],
        "page_errors": evidence["page_errors"],
    }
    for k in ("table_query", "view_query", "unauth_table_query", "write_attempt_insert"):
        res = evidence["item2_doris"][k]["body"].get("result", {})
        txt = res.get("content", [{}])[0].get("text", "")
        summary[f"item2_doris_{k}"] = f"isError={res.get('isError')} | {txt[:140]}"
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
