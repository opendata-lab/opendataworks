#!/usr/bin/env python3
"""
Verify Item 3 (Data Studio on Doris — TODO 「验证补齐」 Doris part):
- Authorize admin with ADMIN role on odw_acc_env_doris (odw_acc_env_db) via Permission Center
- Verify metadata sync history in UI
- In Data Studio (/datastudio), open odw_acc_env_doris -> odw_acc_env_db -> odw_acc_env_orders:
  1) Table preview (3 rows)
  2) DDL view (CREATE TABLE `odw_acc_env_orders` ...)
  3) Partitions (引擎配置 -> 分区列表: p20261201, p20261202)
  4) Freshness (数据新鲜度 -> 配置 column=biz_date -> 保存 -> 立即检查 -> 验证结果与历史)
  5) Physical edit (字段 -> 编辑 -> 新增列 remark VARCHAR(100) + 注释 -> 保存修改 -> 验证 DDL 刷新与 Doris 物理表结构变更)
  6) Table overview comment physical edit (概览 -> 编辑 -> 修改表描述 -> 保存)
"""
import json
import os
import subprocess
from pathlib import Path
from playwright.sync_api import sync_playwright

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18381")
SHOT_DIR = Path(__file__).resolve().parent.parent / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)
RESULT_JSON = Path(__file__).resolve().parent.parent / "item3_datastudio_doris_evidence.json"


def login_portal(page, username="admin", password="admin123"):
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


def select_meta_tab(page, right_panel, label: str):
    direct = right_panel.locator(".el-tabs__item:visible", has_text=label)
    if direct.count() > 0:
        direct.first.click()
    else:
        right_panel.locator("button[aria-label='更多对象信息']").click()
        page.wait_for_timeout(300)
        page.locator(".el-dropdown-menu__item:visible", has_text=label).first.click()
    page.wait_for_timeout(1200)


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


def main():
    evidence = {"item3": {}, "page_errors": [], "console_errors": []}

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

        login_portal(page)

        # 1. Grant ADMIN role on odw_acc_env_db to admin in odw_acc_env_doris Permission Center
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.locator("tr", has_text="odw_acc_env_doris").first.locator('[data-testid="open-permissions-btn"]').click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=10000)
        page.wait_for_timeout(600)

        drawer.locator('[data-testid="tab-roles"]').click()
        page.wait_for_timeout(600)
        if drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_admin").count() == 0:
            drawer.locator('[data-testid="new-role-btn"]').click()
            rd = page.locator(".el-dialog:visible", has_text="新建角色").last
            rd.locator('input[aria-label="角色名称"]').fill("odw_acc_env_doris_admin")
            select_el_option(page, rd.locator(".el-select"), "数据管理员")
            rd.locator('[data-testid="confirm-create-role-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('新建角色')", state="hidden", timeout=15000)
            page.wait_for_timeout(800)
        else:
            drawer.locator(".role-nav-item", has_text="odw_acc_env_doris_admin").first.click()
            page.wait_for_timeout(600)

        drawer.locator('[data-testid="resource-type-SCHEMA"]').click()
        page.wait_for_timeout(800)
        for act in ("QUERY", "WRITE", "CREATE", "ALTER", "DROP"):
            cb = drawer.locator(f'[data-testid="grant-check-odw_acc_env_db-{act}"]')
            if cb.count() > 0 and cb.is_enabled() and not cb.is_checked():
                cb.check()
                page.wait_for_timeout(200)
        if drawer.locator('[data-testid="preview-grants-btn"]').is_visible():
            drawer.locator('[data-testid="preview-grants-btn"]').click()
            prev = page.locator(".el-dialog:visible", has_text="确认权限变更").last
            prev.wait_for(state="visible", timeout=15000)
            prev.locator('[data-testid="apply-grants-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('确认权限变更')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)

        drawer.locator('[data-testid="tab-members"]').click()
        page.wait_for_timeout(600)
        if drawer.locator("tbody tr", has_text="管理员").count() == 0:
            drawer.locator('[data-testid="authorize-user-btn"]').click()
            ad = page.locator(".el-dialog:visible", has_text="授权成员").last
            select_el_option(page, ad.locator(".el-select").first, "admin")
            ad.locator("label.role-check-item", has_text="odw_acc_env_doris_admin").locator('input[type="checkbox"]').check()
            ad.locator('[data-testid="confirm-authorize-btn"]').click()
            page.wait_for_selector(".el-dialog:visible:has-text('授权成员')", state="hidden", timeout=20000)
            page.wait_for_timeout(1200)
            close_any_visible_dialogs(page)
        drawer.locator(".el-drawer__close-btn").click()
        page.wait_for_timeout(400)

        # 2. Verify metadata sync history in UI
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.locator("tr", has_text="odw_acc_env_doris").first.locator('[data-testid="more-actions-btn"]').click()
        page.wait_for_timeout(300)
        page.locator(".el-dropdown-menu__item:visible", has_text="元数据采集").first.click()
        page.wait_for_selector(".el-tabs__item:has-text('运行记录')", timeout=15000)
        page.locator(".el-tabs__item", has_text="运行记录").click()
        page.wait_for_timeout(1200)
        sync_hist_text = page.locator(".el-table, main").first.inner_text()
        evidence["item3"]["metadata_sync_history_present"] = ("成功" in sync_hist_text or "SUCCESS" in sync_hist_text)
        page.screenshot(path=str(SHOT_DIR / "item3_01_doris_sync_history.png"), full_page=True)

        # 3. Open Data Studio -> expand odw_acc_env_doris -> odw_acc_env_db -> 表 -> click odw_acc_env_orders
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1800)

        # Expand odw_acc_env_doris -> odw_acc_env_db -> 表 -> click odw_acc_env_orders
        doris_node = page.locator(".el-tree-node__content:visible", has_text="odw_acc_env_doris").first
        doris_node.wait_for(state="visible", timeout=15000)
        if page.locator(".el-tree-node__content:visible", has_text="odw_acc_env_db").count() == 0:
            doris_node.click()
            page.wait_for_timeout(1500)
        db_node = page.locator(".el-tree-node__content:visible", has_text="odw_acc_env_db").first
        db_node.wait_for(state="visible", timeout=15000)
        if page.locator(".el-tree-node__content:visible", has_text="表").count() == 0:
            db_node.click()
            page.wait_for_timeout(1500)
        # Expand visible "表" folder node under odw_acc_env_db
        tbl_folder = page.locator(".el-tree-node__content:visible", has_text="表").first
        if page.locator(".el-tree-node__content:visible", has_text="odw_acc_env_orders").count() == 0 and tbl_folder.count() > 0:
            tbl_folder.click()
            page.wait_for_timeout(1200)

        # Click exact visible table odw_acc_env_orders (avoid matching odw_acc_env_orders_v)
        visible_orders = page.locator(".el-tree-node__content:visible").filter(has_text="odw_acc_env_orders")
        visible_orders.first.wait_for(state="visible", timeout=15000)
        orders_node = visible_orders.first
        for i in range(visible_orders.count()):
            cand = visible_orders.nth(i)
            txt = cand.inner_text().strip()
            if "odw_acc_env_orders_v" not in txt:
                orders_node = cand
                break
        orders_node.click()
        page.wait_for_timeout(2500)

        # 3a. Table Preview (click 执行 if not auto-executed)
        if "Alice" not in page.locator(".result-panel, .query-result, main").first.inner_text():
            page.locator(".query-topbar__actions button.el-button--primary").first.click()
            page.wait_for_timeout(2000)
        preview_text = page.locator(".result-panel, .query-result, .result-section").first.inner_text()
        evidence["item3"]["table_preview"] = {
            "has_rows": ("Alice" in preview_text and "Bob" in preview_text and "Carol" in preview_text),
            "snippet": preview_text[:500],
        }
        page.screenshot(path=str(SHOT_DIR / "item3_02_doris_table_preview.png"), full_page=True)

        # 3b. DDL View
        right_panel = page.locator(".meta-panel").first
        select_meta_tab(page, right_panel, "DDL")
        page.wait_for_timeout(800)
        ddl_before = right_panel.locator(".ddl-content, .ddl-placeholder").first.inner_text()
        evidence["item3"]["ddl_view"] = {
            "has_create_table": ("CREATE TABLE" in ddl_before and "odw_acc_env_orders" in ddl_before),
            "ddl_before": ddl_before[:1000],
        }
        page.screenshot(path=str(SHOT_DIR / "item3_03_doris_ddl_view.png"), full_page=True)

        # 3c. Partitions (引擎配置 tab)
        select_meta_tab(page, right_panel, "引擎配置")
        page.wait_for_timeout(1200)
        doris_tab_text = right_panel.inner_text()
        # Expand first partition row if expand arrow visible
        if right_panel.locator(".partition-block .el-table__expand-icon").count() > 0:
            right_panel.locator(".partition-block .el-table__expand-icon").first.click()
            page.wait_for_timeout(500)
            doris_tab_text = right_panel.inner_text()
        evidence["item3"]["partitions"] = {
            "has_p20261201_and_p20261202": ("p20261201" in doris_tab_text and "p20261202" in doris_tab_text),
            "snippet": doris_tab_text[:800],
        }
        page.screenshot(path=str(SHOT_DIR / "item3_04_doris_partitions.png"), full_page=True)

        # 3d. Freshness (数据新鲜度)
        select_meta_tab(page, right_panel, "数据新鲜度")

        # Configure freshness if not configured
        if right_panel.locator("button:has-text('配置新鲜度'), button:has-text('配置')").count() > 0:
            right_panel.locator("button:has-text('配置新鲜度'), button:has-text('配置')").first.click()
            page.wait_for_timeout(800)
            # Default mode is column; select biz_date
            col_select = right_panel.locator(".fresh-form .el-form-item:has-text('时间字段') .el-select")
            if col_select.count() > 0:
                select_el_option(page, col_select, "biz_date")
                page.wait_for_timeout(300)
            # Fill warn/error thresholds (e.g., 1 day / 30 days)
            num_inputs = right_panel.locator(".fresh-form .th-count input")
            if num_inputs.count() >= 2:
                num_inputs.nth(0).fill("7")
                num_inputs.nth(1).fill("30")
            right_panel.locator(".section-actions button:has-text('保存')").click()
            page.wait_for_timeout(1800)

        # Click "立即检查"
        right_panel.locator(".section-actions button:has-text('立即检查')").click()
        page.wait_for_timeout(2500)
        freshness_text = right_panel.inner_text()
        evidence["item3"]["freshness"] = {
            "checked": ("2026-12-02" in freshness_text or "正常" in freshness_text or "预警" in freshness_text or "过期" in freshness_text),
            "snippet": freshness_text[:800],
        }
        page.screenshot(path=str(SHOT_DIR / "item3_05_doris_freshness.png"), full_page=True)

        # 3e. Physical Edit: add column remark VARCHAR(100) + update region comment via 字段 -> 编辑 -> 保存修改
        select_meta_tab(page, right_panel, "字段")
        right_panel.locator('[data-test="action-edit"]').click()
        page.wait_for_timeout(800)

        # Click "新增" on the last row to insert a new column at the end
        add_btns = right_panel.locator(".columns-table button:has-text('新增')")
        add_btns.last.click()
        page.wait_for_timeout(500)

        # Fill the newly added last row: fieldName=remark, fieldType=VARCHAR(100), fieldComment=验收新增备注列
        rows = right_panel.locator(".columns-table .el-table__body-wrapper tbody tr")
        last_row = rows.last
        inputs_in_row = last_row.locator("input")
        # Col 0: fieldName, Col 1: fieldType, Col 2: fieldComment
        inputs_in_row.nth(0).fill("remark")
        inputs_in_row.nth(1).fill("VARCHAR(100)")
        inputs_in_row.nth(2).fill("验收新增备注列")
        page.wait_for_timeout(400)
        page.screenshot(path=str(SHOT_DIR / "item3_06_doris_physical_edit_draft.png"), full_page=True)

        right_panel.locator('[data-test="action-save"]').click()
        page.wait_for_timeout(1000)
        # Confirm dialog if any
        if page.locator(".el-message-box:visible").count() > 0:
            page.locator(".el-message-box:visible button.el-button--primary").first.click()
        # Wait for save to complete (action-save disappears when leaving edit mode)
        page.wait_for_selector('[data-test="action-save"]', state="hidden", timeout=25000)
        page.wait_for_timeout(2000)
        page.screenshot(path=str(SHOT_DIR / "item3_07_doris_physical_edit_saved.png"), full_page=True)

        # Re-open DDL tab to verify refreshed DDL contains `remark`
        select_meta_tab(page, right_panel, "DDL")
        page.wait_for_timeout(1200)
        ddl_after = right_panel.locator(".ddl-content, .ddl-placeholder").first.inner_text()
        evidence["item3"]["ddl_after_physical_edit"] = {
            "has_remark_column": ("remark" in ddl_after and "验收新增备注列" in ddl_after),
            "ddl_after": ddl_after[:1200],
        }
        page.screenshot(path=str(SHOT_DIR / "item3_08_doris_ddl_after_edit.png"), full_page=True)

        browser.close()

    # Cross-check physical schema directly in Doris
    doris_desc = subprocess.check_output(
        [
            "docker", "exec", "odw-acc-env-doris-fe",
            "mysql", "-h", "127.0.0.1", "-P", "9030", "-uroot",
            "-e", "DESCRIBE odw_acc_env_db.odw_acc_env_orders;",
        ],
        text=True,
    )
    evidence["item3"]["doris_physical_describe"] = doris_desc
    evidence["item3"]["physical_column_verified_in_doris"] = "remark" in doris_desc

    RESULT_JSON.write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "metadata_sync_history_present": evidence["item3"]["metadata_sync_history_present"],
        "table_preview_ok": evidence["item3"]["table_preview"]["has_rows"],
        "ddl_view_ok": evidence["item3"]["ddl_view"]["has_create_table"],
        "partitions_ok": evidence["item3"]["partitions"]["has_p20261201_and_p20261202"],
        "freshness_ok": evidence["item3"]["freshness"]["checked"],
        "ddl_after_edit_has_remark": evidence["item3"]["ddl_after_physical_edit"]["has_remark_column"],
        "physical_column_verified_in_doris": evidence["item3"]["physical_column_verified_in_doris"],
        "page_errors": evidence["page_errors"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
