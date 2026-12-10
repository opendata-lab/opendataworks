#!/usr/bin/env python3
"""
Verify Item 4 (Permission matrix browser closure on PostgreSQL) and
Item 2 (PG part: Service account + Bearer token via MCP HTTP).

All portal actions are performed via Playwright against http://127.0.0.1:18381;
MCP checks use direct HTTP POST to http://127.0.0.1:18380/api/mcp/.
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
MCP_URL = os.environ.get("MCP_URL", "http://127.0.0.1:18380/api/mcp/")
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)
RESULT_JSON = Path(__file__).resolve().parent.parent / "item4_item2_pg_evidence.json"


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
    # Streamable HTTP SSE format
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


def login_portal(page, username="admin", password="admin123"):
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    page.locator('input[placeholder*="用户名"], input[type="text"]').first.fill(username)
    page.locator('input[type="password"]').first.fill(password)
    page.locator('button.login-button').first.click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=15000)
    page.wait_for_load_state("networkidle")


def select_el_option(page, trigger_locator, option_text: str):
    trigger_locator.click()
    dropdown = page.locator(".el-select-dropdown:visible").last
    dropdown.locator(".el-select-dropdown__item", has_text=option_text).first.click()


def main():
    evidence = {"item4": {}, "item2_pg": {}, "console_errors": [], "page_errors": []}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(viewport={"width": 1440, "height": 960})
        page = context.new_page()
        page.on("pageerror", lambda err: evidence["page_errors"].append(str(err)))
        page.on(
            "console",
            lambda msg: evidence["console_errors"].append(msg.text)
            if msg.type == "error"
            else None,
        )

        # 1. Login as admin
        login_portal(page)

        # 2. Go to Datasource Management and create PG datasource odw_acc_env_pg
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("button:has-text('新增数据源')", timeout=10000)
        if page.locator("tr", has_text="odw_acc_env_pg").count() == 0:
            page.locator("button:has-text('新增数据源')").click()
            dialog = page.locator(".el-dialog:visible").last
            dialog.locator('.el-form-item:has-text("数据源名称") input').fill("odw_acc_env_pg")
            select_el_option(
                page, dialog.locator('.el-form-item:has-text("类型") .el-select'), "PostgreSQL"
            )
            dialog.locator('.el-form-item:has-text("地址") input').first.fill("postgres")
            dialog.locator('[data-testid="field-fePort"] input').fill("5432")
            dialog.locator('.el-form-item:has-text("连接数据库") input').first.fill("odw_acc_env_db")
            dialog.locator('.el-form-item:has-text("用户名") input').first.fill("postgres")
            dialog.locator('.el-form-item:has-text("密码") input').first.fill("pgadmin123")
            dialog.locator("button:has-text('保存')").last.click()
            page.wait_for_selector("tr:has-text('odw_acc_env_pg')", timeout=15000)

        # Test connection on odw_acc_env_pg
        pg_row = page.locator("tr", has_text="odw_acc_env_pg").first
        pg_row.locator("button:has-text('测试连接')").click()
        page.wait_for_timeout(1200)
        page.screenshot(path=str(SHOT_DIR / "item4_01_pg_datasource.png"), full_page=True)
        evidence["item4"]["datasource_created"] = True

        # 3. Open Permission Center for odw_acc_env_pg
        pg_row.locator('[data-testid="open-permissions-btn"]').click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(800)

        # Configure management connection
        drawer.locator('[data-testid="open-management-btn"]').click()
        mgmt_dlg = page.locator(".el-dialog:visible", has_text="授权管理连接").last
        mgmt_dlg.locator("input").nth(0).fill("postgres")
        mgmt_dlg.locator('input[type="password"]').fill("pgadmin123")
        mgmt_dlg.locator("button:has-text('保存')").click()
        page.wait_for_selector(".el-dialog:visible:has-text('授权管理连接')", state="hidden", timeout=15000)
        page.wait_for_timeout(800)
        page.screenshot(path=str(SHOT_DIR / "item4_02_pg_mgmt_conn.png"), full_page=True)
        evidence["item4"]["management_connection_configured"] = True

        # 4. Switch to Roles tab -> Create or select role odw_acc_env_pg_matrix (READONLY)
        drawer.locator('[data-testid="tab-roles"]').click()
        page.wait_for_timeout(600)
        if drawer.locator(".role-nav-item", has_text="odw_acc_env_pg_matrix").count() == 0:
            drawer.locator('[data-testid="new-role-btn"]').click()
            role_dlg = page.locator(".el-dialog:visible", has_text="新建角色").last
            role_dlg.locator('input[aria-label="角色名称"]').fill("odw_acc_env_pg_matrix")
            role_dlg.locator('[data-testid="confirm-create-role-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('新建角色')", state="hidden", timeout=15000)
            page.wait_for_timeout(800)
        else:
            drawer.locator(".role-nav-item", has_text="odw_acc_env_pg_matrix").first.click()
            page.wait_for_timeout(600)

        # 5. Matrix navigation: TABLE -> schema odw_acc_env_s1 -> check odw_acc_env_items QUERY
        drawer.locator('[data-testid="resource-type-TABLE"]').click()
        page.wait_for_timeout(800)
        db_select = drawer.locator(".db-select")
        select_el_option(page, db_select, "odw_acc_env_s1")
        page.wait_for_timeout(800)

        # Check QUERY on odw_acc_env_items
        items_read_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_items-QUERY"]')
        if not items_read_cb.is_checked():
            items_read_cb.check()
            page.wait_for_timeout(400)

        # Switch to VIEW -> check odw_acc_env_items_v QUERY
        drawer.locator('[data-testid="resource-type-VIEW"]').click()
        page.wait_for_timeout(800)
        view_read_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_items_v-QUERY"]')
        if not view_read_cb.is_checked():
            view_read_cb.check()
            page.wait_for_timeout(400)

        # Verify resource type counters & savebar show pending changes
        table_tab_text = drawer.locator('[data-testid="resource-type-TABLE"]').inner_text()
        view_tab_text = drawer.locator('[data-testid="resource-type-VIEW"]').inner_text()
        savebar_text = drawer.locator('[data-testid="role-savebar"]').inner_text() if drawer.locator('[data-testid="role-savebar"]').is_visible() else "(already applied)"
        evidence["item4"]["matrix_counts_before_apply"] = {
            "table_tab": table_tab_text,
            "view_tab": view_tab_text,
            "savebar": savebar_text,
        }

        # Toggle "仅看已授权/变更" checkbox to verify matrix filtering
        drawer.locator("label:has-text('仅看已授权/变更')").click()
        page.wait_for_timeout(500)
        only_granted_rows = drawer.locator(".permission-matrix-table tbody tr").count()
        evidence["item4"]["only_granted_view_rows"] = only_granted_rows
        page.screenshot(path=str(SHOT_DIR / "item4_03_pg_matrix_draft.png"), full_page=True)
        # Uncheck only_granted so normal browsing works afterwards
        drawer.locator("label:has-text('仅看已授权/变更')").click()
        page.wait_for_timeout(400)

        # 6. Preview -> Inspect SQL & change rows -> Apply (if draft has changes)
        if drawer.locator('[data-testid="preview-grants-btn"]').is_visible():
            drawer.locator('[data-testid="preview-grants-btn"]').click()
            preview_dlg = page.locator(".el-dialog:visible", has_text="确认权限变更").last
            preview_dlg.wait_for(state="visible", timeout=15000)
            preview_dlg.locator("summary").click()
            page.wait_for_timeout(300)
            preview_sql_1 = preview_dlg.locator('[data-testid="preview-sql"]').inner_text()
            preview_changes_1 = preview_dlg.locator('[data-testid="preview-changes"]').inner_text()
            evidence["item4"]["preview_ro_sql"] = preview_sql_1
            evidence["item4"]["preview_ro_changes"] = preview_changes_1
            page.screenshot(path=str(SHOT_DIR / "item4_04_pg_preview.png"), full_page=True)

            preview_dlg.locator('[data-testid="apply-grants-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            # Operation detail dialog may open after apply; capture and close if visible
            if page.locator(".el-dialog:visible").count() > 0:
                page.screenshot(path=str(SHOT_DIR / "item4_05_pg_applied.png"), full_page=True)
                page.locator(".el-dialog:visible .el-dialog__headerbtn, .el-dialog:visible button:has-text('关闭')").first.click()
                page.wait_for_timeout(500)
            else:
                page.screenshot(path=str(SHOT_DIR / "item4_05_pg_applied.png"), full_page=True)

        # 7. Template edit: READ_ONLY -> READ_WRITE
        drawer.locator("button:has-text('编辑角色')").click()
        edit_dlg = page.locator(".el-dialog:visible", has_text="编辑角色").last
        select_el_option(page, edit_dlg.locator(".el-select"), "读写")
        edit_dlg.locator("button:has-text('保存')").click()
        page.wait_for_selector(".el-dialog:visible:has-text('编辑角色')", state="hidden", timeout=15000)
        page.wait_for_timeout(800)

        # Switch to TABLE, verify WRITE checkbox is now enabled, check WRITE on odw_acc_env_items
        drawer.locator('[data-testid="resource-type-TABLE"]').click()
        page.wait_for_timeout(600)
        write_cb = drawer.locator('[data-testid="grant-check-odw_acc_env_items-WRITE"]')
        expect(write_cb).to_be_enabled(timeout=5000)
        write_cb.check()
        page.wait_for_timeout(400)
        page.screenshot(path=str(SHOT_DIR / "item4_06_pg_template_edit_rw.png"), full_page=True)

        drawer.locator('[data-testid="preview-grants-btn"]').click()
        preview_dlg = page.locator(".el-dialog:visible", has_text="确认权限变更").last
        preview_dlg.wait_for(state="visible", timeout=15000)
        preview_dlg.locator("summary").click()
        preview_sql_2 = preview_dlg.locator('[data-testid="preview-sql"]').inner_text()
        evidence["item4"]["preview_rw_sql"] = preview_sql_2
        page.screenshot(path=str(SHOT_DIR / "item4_07_pg_rw_preview.png"), full_page=True)
        preview_dlg.locator('[data-testid="apply-grants-btn"]').click()
        page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
        page.wait_for_timeout(1000)
        if page.locator(".el-dialog:visible").count() > 0:
            page.locator(".el-dialog:visible .el-dialog__headerbtn, .el-dialog:visible button:has-text('关闭')").first.click()
            page.wait_for_timeout(400)

        # 8. Template downgrade guard: attempt changing back to READ_ONLY while WRITE is granted
        drawer.locator("button:has-text('编辑角色')").click()
        edit_dlg = page.locator(".el-dialog:visible", has_text="编辑角色").last
        select_el_option(page, edit_dlg.locator(".el-select"), "只读")
        edit_dlg.locator("button:has-text('保存')").click()
        page.wait_for_timeout(1000)
        downgrade_error = edit_dlg.locator('[role="alert"]').inner_text() if edit_dlg.locator('[role="alert"]').count() else ""
        evidence["item4"]["template_downgrade_blocked_error"] = downgrade_error
        page.screenshot(path=str(SHOT_DIR / "item4_08_pg_template_downgrade_blocked.png"), full_page=True)
        edit_dlg.locator("button:has-text('取消')").click()
        page.wait_for_timeout(400)

        # Revoke WRITE on odw_acc_env_items, preview -> apply, then switch template back to READ_ONLY
        drawer.locator('[data-testid="grant-check-odw_acc_env_items-WRITE"]').uncheck()
        page.wait_for_timeout(400)
        drawer.locator('[data-testid="preview-grants-btn"]').click()
        preview_dlg = page.locator(".el-dialog:visible", has_text="确认权限变更").last
        preview_dlg.wait_for(state="visible", timeout=15000)
        preview_dlg.locator("summary").click()
        preview_sql_3 = preview_dlg.locator('[data-testid="preview-sql"]').inner_text()
        evidence["item4"]["preview_revoke_write_sql"] = preview_sql_3
        preview_dlg.locator('[data-testid="apply-grants-btn"]').click()
        page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
        page.wait_for_timeout(1000)
        if page.locator(".el-dialog:visible").count() > 0:
            page.locator(".el-dialog:visible .el-dialog__headerbtn, .el-dialog:visible button:has-text('关闭')").first.click()
            page.wait_for_timeout(400)

        drawer.locator("button:has-text('编辑角色')").click()
        edit_dlg = page.locator(".el-dialog:visible", has_text="编辑角色").last
        select_el_option(page, edit_dlg.locator(".el-select"), "只读")
        edit_dlg.locator("button:has-text('保存')").click()
        page.wait_for_selector(".el-dialog:visible:has-text('编辑角色')", state="hidden", timeout=15000)
        page.wait_for_timeout(600)
        evidence["item4"]["template_downgraded_after_revoke"] = True

        # 9. Authorize admin on PG for Item 4 native readback
        drawer.locator('[data-testid="tab-members"]').click()
        page.wait_for_timeout(600)
        if drawer.locator("tbody tr", has_text="管理员").count() == 0:
            drawer.locator('[data-testid="authorize-user-btn"]').click()
            auth_dlg = page.locator(".el-dialog:visible", has_text="授权成员").last
            select_el_option(page, auth_dlg.locator('.el-select').first, "admin")
            auth_dlg.locator("label.role-check-item", has_text="odw_acc_env_pg_matrix").locator('input[type="checkbox"]').check()
            auth_dlg.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            if page.locator(".el-dialog:visible").count() > 0:
                page.locator(".el-dialog:visible .el-dialog__headerbtn, .el-dialog:visible button:has-text('关闭')").first.click()
                page.wait_for_timeout(400)

        # Click "权限诊断" on admin row to verify native PG readback in browser
        admin_member_row = drawer.locator("tbody tr", has_text="管理员").first
        admin_member_row.locator('[data-testid="inspect-member-btn"]').click()
        inspect_dlg = page.locator(".el-dialog:visible", has_text="权限诊断").last
        inspect_dlg.wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(1500)
        inspect_text = inspect_dlg.inner_text()
        evidence["item4"]["native_readback_dialog_text"] = inspect_text
        page.screenshot(path=str(SHOT_DIR / "item4_09_pg_native_readback.png"), full_page=True)
        inspect_dlg.locator(".el-dialog__headerbtn, button:has-text('关闭')").first.click()
        page.wait_for_timeout(400)

        # Close drawer
        drawer.locator(".el-drawer__close-btn").click()
        page.wait_for_timeout(500)

        # =====================================================================
        # ITEM 2 (PG part): Create Service Account + Token via UI -> Authorize PG -> MCP HTTP -> Revoke
        # =====================================================================
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.wait_for_selector("text=服务账号", timeout=10000)
        page.locator(".el-tabs__item", has_text="服务账号").click()
        page.wait_for_timeout(600)

        if page.locator("tr", has_text="odw_acc_env_svc").count() == 0:
            page.locator('[data-testid="new-user-btn"]').click()
            u_dlg = page.locator(".el-dialog:visible").last
            u_dlg.locator('input[aria-label="账号名称"]').fill("odw_acc_env_svc")
            u_dlg.locator('textarea[aria-label="服务账号用途"]').fill("PG and Doris MCP verification")
            u_dlg.locator("button:has-text('确定'), button:has-text('保存'), button:has-text('创建')").last.click()
            page.wait_for_selector("tr:has-text('odw_acc_env_svc')", timeout=15000)
            page.wait_for_timeout(600)

        # Open "管理 Token" for odw_acc_env_svc (creating a service account auto-opens it)
        if page.locator('.el-dialog:visible', has_text="管理 Token").count() == 0:
            svc_row = page.locator("tr", has_text="odw_acc_env_svc").first
            svc_row.locator("button:has-text('管理 Token')").click()
        tok_dlg = page.locator(".el-dialog:visible", has_text="管理 Token").last
        tok_dlg.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(500)
        # Fill token name and click generate
        tok_dlg.locator('input[aria-label="Token名称"]').fill("pg-mcp-token-1")
        tok_dlg.locator("button:has-text('创建 Token')").click()
        tok_dlg.locator('[data-testid="token-reveal"]').wait_for(state="visible", timeout=15000)
        pg_token = tok_dlg.locator('[data-testid="token-reveal"] textarea').input_value().strip()
        assert pg_token.startswith("odw_sa_"), f"Unexpected token: {pg_token[:40]}"
        evidence["item2_pg"]["token_prefix"] = pg_token[:16] + "..."
        page.screenshot(path=str(SHOT_DIR / "item2_01_pg_service_token_created.png"), full_page=True)
        # Close token dialog
        tok_dlg.locator("button:has-text('我已保存')").click()
        page.wait_for_timeout(200)
        tok_dlg.locator("button:has-text('关闭')").click()
        page.wait_for_timeout(400)

        # Authorize odw_acc_env_svc on PG datasource with read-only role odw_acc_env_pg_matrix
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.locator("tr", has_text="odw_acc_env_pg").first.locator('[data-testid="open-permissions-btn"]').click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(600)
        if drawer.locator("tr", has_text="odw_acc_env_svc").count() == 0:
            drawer.locator('[data-testid="authorize-agent-btn"]').click()
            auth_dlg = page.locator(".el-dialog:visible", has_text="授权成员").last
            page.wait_for_timeout(300)
            select_el_option(page, auth_dlg.locator(".el-select").first, "odw_acc_env_svc")
            auth_dlg.locator("label.role-check-item", has_text="odw_acc_env_pg_matrix").locator('input[type="checkbox"]').check()
            auth_dlg.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            if page.locator(".el-dialog:visible").count() > 0:
                page.locator(".el-dialog:visible .el-dialog__headerbtn, .el-dialog:visible button:has-text('关闭')").first.click()
                page.wait_for_timeout(400)
        page.screenshot(path=str(SHOT_DIR / "item2_02_pg_svc_authorized.png"), full_page=True)
        drawer.locator(".el-drawer__close-btn").click()

        # Run MCP HTTP checks on PG using pg_token
        st_init, sid, resp_init = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2025-03-26",
                    "capabilities": {},
                    "clientInfo": {"name": "odw-acc-env-verifier", "version": "1.0"},
                },
            },
        )
        evidence["item2_pg"]["mcp_initialize"] = {"status": st_init, "session_id": sid, "body": resp_init}

        st_table, sid, resp_table = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 2,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "SELECT item_id, item_name, price FROM odw_acc_env_s1.odw_acc_env_items ORDER BY item_id",
                    },
                },
            },
            sid,
        )
        evidence["item2_pg"]["mcp_table_query"] = {"status": st_table, "body": resp_table}

        st_view, sid, resp_view = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "SELECT item_id, item_name, price FROM odw_acc_env_s1.odw_acc_env_items_v ORDER BY item_id",
                    },
                },
            },
            sid,
        )
        evidence["item2_pg"]["mcp_view_query"] = {"status": st_view, "body": resp_view}

        st_unauth, sid, resp_unauth = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 4,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "SELECT * FROM odw_acc_env_s1.odw_acc_env_audit",
                    },
                },
            },
            sid,
        )
        evidence["item2_pg"]["mcp_unauth_table_query"] = {"status": st_unauth, "body": resp_unauth}

        st_write, sid, resp_write = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 5,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "INSERT INTO odw_acc_env_s1.odw_acc_env_items (item_id, item_name, price) VALUES (99, 'hack', 1.00)",
                    },
                },
            },
            sid,
        )
        evidence["item2_pg"]["mcp_write_attempt"] = {"status": st_write, "body": resp_write}

        # Revoke pg-mcp-token-1 in the portal UI
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="服务账号").click()
        page.wait_for_timeout(500)
        page.locator("tr", has_text="odw_acc_env_svc").first.locator("button:has-text('管理 Token')").click()
        tok_dlg = page.locator(".el-dialog:visible, .el-drawer:visible").last
        tok_dlg.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(500)
        tok_dlg.locator("tr", has_text="pg-mcp-token-1").first.locator("button:has-text('撤销')").click()
        page.wait_for_timeout(400)
        # Confirm messagebox if shown
        if page.locator(".el-message-box:visible").count() > 0:
            page.locator(".el-message-box:visible button:has-text('确认撤销')").first.click()
        page.wait_for_timeout(1000)
        page.screenshot(path=str(SHOT_DIR / "item2_03_pg_token_revoked.png"), full_page=True)

        # Confirm MCP rejects revoked token
        st_revoked, _, resp_revoked = mcp_request(
            pg_token,
            {
                "jsonrpc": "2.0",
                "id": 6,
                "method": "tools/call",
                "params": {
                    "name": "odw_query_readonly",
                    "arguments": {
                        "database": "odw_acc_env_s1",
                        "preferredEngine": "postgresql",
                        "sql": "SELECT 1",
                    },
                },
            },
        )
        evidence["item2_pg"]["mcp_after_revoke"] = {"status": st_revoked, "body": resp_revoked}

        browser.close()

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "item4_ok": bool(evidence["item4"].get("template_downgraded_after_revoke")),
        "item4_downgrade_err": evidence["item4"].get("template_downgrade_blocked_error"),
        "item2_pg_init": evidence["item2_pg"]["mcp_initialize"]["status"],
        "item2_pg_table": evidence["item2_pg"]["mcp_table_query"]["status"],
        "item2_pg_view": evidence["item2_pg"]["mcp_view_query"]["status"],
        "item2_pg_unauth": evidence["item2_pg"]["mcp_unauth_table_query"]["status"],
        "item2_pg_write": evidence["item2_pg"]["mcp_write_attempt"]["status"],
        "item2_pg_revoked": evidence["item2_pg"]["mcp_after_revoke"]["status"],
        "console_errors": evidence["console_errors"],
        "page_errors": evidence["page_errors"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
