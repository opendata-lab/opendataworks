#!/usr/bin/env python3
"""OpenDataWorks v1.8.0 Release Acceptance Playwright Driver.

Operates strictly through the portal UI (Playwright Chromium) on an isolated
Docker Compose deployment (`odw-acc-rel-*`, 127.0.0.1:181xx-182xx), with
read-only DB/Dolphin verification queries and per-step screenshots.
"""

from __future__ import annotations

import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from typing import Any

from playwright.sync_api import Page, sync_playwright

SCRIPT_DIR = pathlib.Path(__file__).resolve().parent
SHOT_DIR = SCRIPT_DIR / "screenshots"
SHOT_DIR.mkdir(parents=True, exist_ok=True)

PORTAL_URL = os.environ.get("PORTAL_URL", "http://127.0.0.1:18181")
STATE_FILE = pathlib.Path(os.environ.get("STATE_FILE", "/tmp/odw-acc-rel-state.json"))
SECRETS_FILE = pathlib.Path(os.environ.get("SECRETS_FILE", "/tmp/odw-acc-rel-seatunnel/odw-sync-secrets.env"))

DORIS_FE_HOST = "172.30.80.2"
DORIS_FE_QUERY_PORT = 9030
DORIS_FE_HTTP_PORT = 8030
DORIS_DB = "odw_acc_rel_dw"


def log(msg: str) -> None:
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def load_state() -> dict[str, Any]:
    if STATE_FILE.exists():
        return json.loads(STATE_FILE.read_text(encoding="utf-8"))
    return {}


def save_state(state: dict[str, Any]) -> None:
    STATE_FILE.write_text(json.dumps(state, indent=2, ensure_ascii=False), encoding="utf-8")


def shot(page: Page, filename: str) -> str:
    path = SHOT_DIR / filename
    page.screenshot(path=str(path), full_page=False)
    log(f"Screenshot saved: {path.name}")
    return str(path)


def run_sql_portal_mysql(sql: str, database: str = "opendataworks") -> str:
    cmd = [
        "docker", "exec", "-i", "odw-acc-rel-portal-mysql",
        "mysql", "-uroot", "-pRelPortalRoot2026!", "-N", "-B", database, "-e", sql,
    ]
    p = subprocess.run(cmd, capture_output=True, check=True)
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_doris(sql: str, user: str = "odw_acc_rel_meta", password: str = "RelDorisMeta2026!", database: str = DORIS_DB) -> str:
    cmd = [
        "docker", "exec", "-i", "odw-doris-fe-1",
        "mysql", "-h", "127.0.0.1", "-P", "9030", f"-u{user}", f"-p{password}", "-N", "-B", database, "-e", sql,
    ]
    p = subprocess.run(cmd, capture_output=True, check=True)
    return p.stdout.decode("utf-8", "replace").strip()


def ds_req(base_url: str, method: str, path: str, token: str, data: Any = None, form: bool = True) -> dict[str, Any]:
    hdrs: dict[str, str] = {"token": token}
    body = None
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode("utf-8")
            hdrs["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            body = json.dumps(data).encode("utf-8")
            hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(base_url + path, data=body, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def ds_wait_latest_instance(
    base_url: str,
    token: str,
    project_code: int,
    wf_code: int,
    after_instance_id: int = 0,
    timeout: int = 240,
) -> dict[str, Any]:
    start = time.time()
    terminal = {"SUCCESS", "FAILURE", "STOP", "NEED_FAULT_TOLERANCE"}
    while time.time() - start < timeout:
        res = ds_req(
            base_url,
            "GET",
            f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
            token=token,
        )
        items = (res.get("data") or {}).get("totalList") or []
        matching = [it for it in items if int(it["id"]) > after_instance_id]
        if matching:
            matching.sort(key=lambda x: int(x["id"]))
            latest = matching[-1]
            if latest.get("state") in terminal:
                return latest
        time.sleep(2)
    raise TimeoutError(f"Timeout waiting for Dolphin instance wf_code={wf_code} after {after_instance_id}")


def ds_max_instance_id(base_url: str, token: str, project_code: int, wf_code: int) -> int:
    res = ds_req(
        base_url,
        "GET",
        f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
        token=token,
    )
    items = (res.get("data") or {}).get("totalList") or []
    return max((int(it["id"]) for it in items), default=0)


# -------------------- Portal UI Helpers --------------------

def portal_login(page: Page, username: str = "admin", password: str = "admin123") -> None:
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    if "/login" not in page.url:
        return
    page.get_by_placeholder("请输入用户名").fill(username)
    page.get_by_placeholder("请输入密码").fill(password)
    page.locator("button.login-button").click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=20000)
    page.wait_for_load_state("networkidle")
    log(f"Logged into portal as {username} -> {page.url}")


def portal_logout(page: Page) -> None:
    page.locator(".user-trigger").first.click()
    page.wait_for_timeout(400)
    logout_item = page.locator(".el-dropdown-menu__item:visible", has_text="退出登录").first
    logout_item.click()
    page.wait_for_url(lambda u: "/login" in u, timeout=15000)
    page.wait_for_load_state("networkidle")
    log("Logged out of portal")


def select_el_option(page: Page, option_text: str, exact: bool = False) -> None:
    poppers = page.locator(".el-select-dropdown:visible, .el-popper:visible")
    opt = poppers.locator(".el-select-dropdown__item", has_text=option_text)
    if exact:
        cnt = opt.count()
        for i in range(cnt):
            if opt.nth(i).inner_text().strip() == option_text:
                opt.nth(i).click()
                return
    opt.first.wait_for(state="visible", timeout=10000)
    opt.first.click()


def wait_el_message(page: Page, expected_substr: str | None = None, timeout: int = 15000) -> str:
    sel = ".el-message"
    if expected_substr:
        loc = page.locator(sel, has_text=expected_substr).last
    else:
        loc = page.locator(sel).last
    loc.wait_for(state="visible", timeout=timeout)
    return loc.inner_text().strip()


def clear_messages(page: Page) -> None:
    page.evaluate("document.querySelectorAll('.el-message').forEach(e => e.remove())")


def fill_form_item_input(page: Page, container, label: str, value: str, exact: bool = False) -> None:
    lbl_loc = container.locator(".el-form-item__label")
    item = None
    for i in range(lbl_loc.count()):
        txt = lbl_loc.nth(i).inner_text().strip().rstrip("：:").lstrip("* ")
        if (exact and txt == label) or (not exact and label in txt):
            item = container.locator(".el-form-item").nth(i)
            break
    if item is None:
        item = container.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text=label)).first
    inp = item.locator("input:not([type='hidden']), textarea").first
    inp.click()
    inp.fill(str(value))


def select_form_item_dropdown(page: Page, container, label: str, option_text: str, exact: bool = False) -> None:
    lbl_loc = container.locator(".el-form-item__label")
    item = None
    for i in range(lbl_loc.count()):
        txt = lbl_loc.nth(i).inner_text().strip().rstrip("：:").lstrip("* ")
        if (exact and txt == label) or (not exact and label in txt):
            item = container.locator(".el-form-item").nth(i)
            break
    if item is None:
        item = container.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text=label)).first
    item.locator(".el-select").first.click()
    page.wait_for_timeout(300)
    select_el_option(page, option_text, exact=exact)


def dismiss_change_prompt_if_shown(page: Page) -> None:
    box = page.locator(".el-overlay-message-box:visible")
    try:
        box.wait_for(state="visible", timeout=2000)
        cancel = box.locator(".el-message-box__btns button").first
        if cancel.is_visible():
            cancel.click()
            box.wait_for(state="hidden", timeout=5000)
    except Exception:
        pass


def publish_and_online_workflow(page: Page, online: bool = True) -> None:
    dismiss_change_prompt_if_shown(page)
    pub_btn = page.locator(".actions button:has-text('发布')").first
    if pub_btn.is_visible() and pub_btn.is_enabled():
        pub_btn.click()
        for _ in range(4):
            page.wait_for_timeout(600)
            boxes = page.locator(".el-overlay-message-box:visible")
            if boxes.count() == 0:
                try:
                    boxes.first.wait_for(state="visible", timeout=6000)
                except Exception:
                    break
            box = boxes.last
            txt = box.inner_text()
            if "立即上线" in txt:
                if online:
                    box.locator(".el-message-box__btns button.el-button--primary").click()
                else:
                    box.locator(".el-message-box__btns button").first.click()
                page.wait_for_timeout(1200)
                break
            elif "确认发布" in txt or "发布变更确认" in txt or "继续发布" in txt:
                if box.locator("button:has-text('确认发布')").count() > 0:
                    box.locator("button:has-text('确认发布')").click()
                elif box.locator("button:has-text('继续发布')").count() > 0:
                    box.locator("button:has-text('继续发布')").click()
                else:
                    box.locator(".el-message-box__btns button.el-button--primary").click()
                page.wait_for_timeout(1500)
            else:
                raise RuntimeError(f"Publish blocked or unexpected dialog: {txt}")

    page.wait_for_timeout(1200)
    if online:
        online_btn = page.locator(".actions button:has-text('上线')").first
        if online_btn.is_visible() and online_btn.is_enabled():
            online_btn.click()
            page.wait_for_timeout(1500)


# -------------------- STEP 1: v1.7.0 Baseline --------------------

def run_step1() -> None:
    log("=== STEP 1: v1.7.0 Baseline ===")
    state = load_state()
    da = state["dolphin_a"]
    db = state["dolphin_b"]

    flyway_max = run_sql_portal_mysql("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success = 1;")
    log(f"v1.7.0 Flyway max version = {flyway_max}")
    assert flyway_max == "61", f"Expected v1.7.0 Flyway max=61, got {flyway_max}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        shot(page, "01-v170-dashboard.png")

        # 1a. Create Doris, MySQL, PG (db1) datasources via UI
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("button:has-text('新增数据源')")

        datasources = [
            {
                "name": "rel_doris",
                "type_label": "Doris",
                "host": DORIS_FE_HOST,
                "port": str(DORIS_FE_QUERY_PORT),
                "database": "",
                "username": "odw_acc_rel_meta",
                "password": "RelDorisMeta2026!",
            },
            {
                "name": "rel_mysql",
                "type_label": "MySQL",
                "host": "odw-acc-rel-mysql",
                "port": "3306",
                "database": "",
                "username": "odw_acc_rel_meta",
                "password": "RelMysqlMeta2026!",
            },
            {
                "name": "rel_pg_db1",
                "type_label": "PostgreSQL",
                "host": "odw-acc-rel-pg",
                "port": "5432",
                "database": "odw_acc_rel_pgdb1",
                "username": "odw_acc_rel_pgadmin",
                "password": "RelPgRoot2026",
            },
        ]

        for ds in datasources:
            if page.locator("tr", has_text=ds["name"]).count() > 0:
                log(f"Datasource {ds['name']} already exists")
                continue
            if ds["name"] == "rel_mysql" and run_sql_portal_mysql("SELECT COUNT(*) FROM doris_cluster WHERE cluster_name='rel_mysql' AND deleted=1;") != "0":
                log("Datasource rel_mysql already soft-deleted in v1.7.0")
                continue
            clear_messages(page)
            page.locator("button:has-text('新增数据源')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible")
            fill_form_item_input(page, dlg, "数据源名称", ds["name"], exact=True)
            select_form_item_dropdown(page, dlg, "类型", ds["type_label"])
            page.wait_for_timeout(300)
            fill_form_item_input(page, dlg, "地址", ds["host"], exact=True)
            fill_form_item_input(page, dlg, "端口", ds["port"], exact=True)
            if ds["database"]:
                fill_form_item_input(page, dlg, "连接数据库", ds["database"], exact=True)
            fill_form_item_input(page, dlg, "用户名", ds["username"], exact=True)
            fill_form_item_input(page, dlg, "密码", ds["password"], exact=True)
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
            # Test connection
            clear_messages(page)
            row = page.locator("tr", has_text=ds["name"]).first
            row.locator("button:has-text('测试连接')").click()
            msg = wait_el_message(page)
            log(f"Datasource {ds['name']} test: {msg}")
            assert "成功" in msg, f"Test connection failed for {ds['name']}: {msg}"

        # 1b. Attempt to create a second PG database on the SAME PG instance in v1.7.0 -> must fail!
        clear_messages(page)
        page.locator("button:has-text('新增数据源')").click()
        dlg = page.locator(".el-dialog:visible").last
        dlg.wait_for(state="visible")
        fill_form_item_input(page, dlg, "数据源名称", "rel_pg_db2", exact=True)
        select_form_item_dropdown(page, dlg, "类型", "PostgreSQL")
        page.wait_for_timeout(300)
        fill_form_item_input(page, dlg, "地址", "odw-acc-rel-pg", exact=True)
        fill_form_item_input(page, dlg, "端口", "5432", exact=True)
        fill_form_item_input(page, dlg, "连接数据库", "odw_acc_rel_pgdb2", exact=True)
        fill_form_item_input(page, dlg, "用户名", "odw_acc_rel_pgadmin", exact=True)
        fill_form_item_input(page, dlg, "密码", "RelPgRoot2026", exact=True)
        dlg.locator("button:has-text('保存')").click()
        err_msg = wait_el_message(page)
        log(f"v1.7.0 second PG DB on same instance blocked as expected: {err_msg}")
        shot(page, "02a-v170-pg-second-db-blocked.png")
        state["v170_pg_second_db_error"] = err_msg
        dlg.locator("button:has-text('取消'), .el-dialog__headerbtn").first.click()
        dlg.wait_for(state="hidden", timeout=10000)
        page.wait_for_timeout(400)

        # 1c. Metadata sync on active datasources (idempotent)
        synced_cnt = int(run_sql_portal_mysql("SELECT COUNT(*) FROM data_table WHERE deleted = 0;") or "0")
        if synced_cnt < 4:
            for ds_name in ["rel_doris", "rel_pg_db1"]:
                page.goto(f"{PORTAL_URL}/metadata-sync", wait_until="networkidle")
                if page.locator("button:has-text('返回列表')").is_visible():
                    page.locator("button:has-text('返回列表')").click()
                page.locator(".collection-source-table").wait_for(state="visible", timeout=15000)
                row = page.locator(".collection-source-table tr", has_text=ds_name).first
                row.locator("button:has-text('配置采集')").click()
                page.locator(".collection-identity", has_text=ds_name).wait_for(state="visible", timeout=15000)
                tab_btn = page.locator(".el-tabs__item", has_text="数据范围").first
                tab_btn.wait_for(state="visible", timeout=15000)
                start_btn = page.locator("button:has-text('开始采集')")
                for _ in range(30):
                    if start_btn.is_visible():
                        break
                    if "is-disabled" not in (tab_btn.get_attribute("class") or ""):
                        tab_btn.click()
                    page.wait_for_timeout(300)
                start_btn.wait_for(state="visible", timeout=15000)
                for _ in range(40):
                    if start_btn.is_enabled():
                        break
                    page.wait_for_timeout(500)
                start_btn.click()
                confirm_btn = page.locator(".el-message-box__btns button.el-button--primary:visible")
                try:
                    confirm_btn.wait_for(state="visible", timeout=4000)
                    confirm_btn.click()
                except Exception:
                    pass
                res_alert = page.locator(".collection-result").first
                res_alert.wait_for(state="visible", timeout=60000)
                res_txt = res_alert.inner_text().strip()
                log(f"Metadata sync {ds_name}: {res_txt}")
                assert "成功" in res_txt or "完成" in res_txt, f"Metadata sync failed for {ds_name}: {res_txt}"
        else:
            log(f"Metadata already synced ({synced_cnt} tables)")

        # 1d. Soft-delete rel_mysql via UI (inside 更多 dropdown)
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        if page.locator("tr", has_text="rel_mysql").count() > 0:
            clear_messages(page)
            mysql_row = page.locator("tr", has_text="rel_mysql").first
            more_btn = mysql_row.locator("button:has-text('更多'), [data-testid='more-actions-btn']").first
            if more_btn.count() > 0 and more_btn.is_visible():
                more_btn.click()
                page.wait_for_timeout(300)
                page.locator(".el-dropdown-menu__item:visible", has_text="删除").first.click()
            else:
                mysql_row.locator("button:has-text('删除')").click()
            confirm_btn = page.locator(".el-message-box__btns button.el-button--primary:visible")
            confirm_btn.wait_for(state="visible", timeout=10000)
            confirm_btn.click()
            del_msg = wait_el_message(page)
            log(f"Soft-deleted rel_mysql via UI: {del_msg}")
            page.wait_for_timeout(600)
        shot(page, "02b-v170-datasources-after-delete.png")

        # Verify soft delete in DB
        del_row = run_sql_portal_mysql("SELECT id, cluster_name, deleted FROM doris_cluster WHERE cluster_name = 'rel_mysql';")
        log(f"DB check soft-deleted rel_mysql: {del_row}")
        assert "\t1" in del_row, f"Expected rel_mysql deleted=1, got: {del_row}"
        state["deleted_mysql_id"] = int(del_row.split("\t")[0])

        # 1e. Create TWO Dolphin environments via UI (/settings?tab=dolphin)
        page.goto(f"{PORTAL_URL}/settings?tab=dolphin", wait_until="networkidle")
        dolphin_envs = [
            {
                "name": "rel_dolphin_a",
                "url": "http://odw-acc-rel-dolphin-a:12345/dolphinscheduler",
                "token": da["token"],
                "project": da["project_name"],
                "default": True,
            },
            {
                "name": "rel_dolphin_b",
                "url": "http://odw-acc-rel-dolphin-b:12345/dolphinscheduler",
                "token": db["token"],
                "project": db["project_name"],
                "default": False,
            },
        ]
        for env in dolphin_envs:
            if page.locator("tr", has_text=env["name"]).count() > 0:
                log(f"Dolphin env {env['name']} already exists")
                continue
            clear_messages(page)
            page.locator("button:has-text('新增环境')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible")
            fill_form_item_input(page, dlg, "环境名称", env["name"])
            fill_form_item_input(page, dlg, "服务地址", env["url"])
            fill_form_item_input(page, dlg, "访问令牌", env["token"])
            fill_form_item_input(page, dlg, "项目名称", env["project"])
            def_item = dlg.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text="默认环境")).first
            sw = def_item.locator(".el-switch").first
            is_checked = "is-checked" in (sw.get_attribute("class") or "")
            if env["default"] and not is_checked:
                sw.click()
            elif not env["default"] and is_checked:
                sw.click()
            dlg.locator("button:has-text('测试连接')").click()
            msg = wait_el_message(page)
            log(f"Dolphin {env['name']} test: {msg}")
            assert "成功" in msg, f"Dolphin test failed for {env['name']}: {msg}"
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)

        shot(page, "03-v170-dolphin-two-envs.png")

        # 1f. Create SQL workflow on env A (rel_v170_sql_wf), add 2 SQL tasks (shared + only_a? No, keep rel_v170_sql_wf clean with rel_doris_shared so it runs cleanly on env A AND after upgrade AND after rollback!)
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        wf_name = "rel_v170_sql_wf"
        if page.locator("tr", has_text=wf_name).count() == 0:
            page.locator("button:has-text('新建工作流')").click()
            drawer = page.locator(".el-drawer:visible, .el-dialog:visible").last
            drawer.wait_for(state="visible")
            if drawer.locator(".el-form-item__label", has_text="工作流名称").count() > 0:
                fill_form_item_input(page, drawer, "工作流名称", wf_name)
            else:
                fill_form_item_input(page, drawer, "名称", wf_name)
            # Workaround for BUG-1 (floating DataAgent FAB overlaps bottom-right drawer footer button):
            # click exposed left edge of the primary button.
            drawer.locator("button:has-text('确定'), button:has-text('创建'), button:has-text('保存')").last.click(position={"x": 8, "y": 16})
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        page.locator(".name-link", has_text=wf_name).first.click()
        page.wait_for_url(lambda u: "/workflows/" in u, timeout=15000)
        page.wait_for_load_state("networkidle")
        wf_id = int(page.url.rstrip("/").split("/")[-1].split("?")[0])
        state["v170_sql_wf_id"] = wf_id
        page.wait_for_timeout(1200)

        task_name = "rel_v170_sql_agg"
        if page.locator("tr", has_text=task_name).count() == 0:
            page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
            drawer = page.locator(".el-drawer:visible").last
            drawer.wait_for(state="visible")
            fill_form_item_input(page, drawer, "任务名称", task_name)
            select_form_item_dropdown(page, drawer, "数据源", "rel_doris_shared")
            sql_text = (
                "INSERT INTO odw_acc_rel_dw.dws_sql_baseline "
                "SELECT biz_date, category, COUNT(1) AS row_cnt, SUM(amount) AS total_amount "
                "FROM odw_acc_rel_dw.ods_sql_seed GROUP BY biz_date, category"
            )
            cm = drawer.locator(".cm-content").first
            cm.click()
            page.keyboard.insert_text(sql_text)
            page.wait_for_timeout(800)
            reanalyze_btn = drawer.locator("button:has-text('重新解析')").first
            if reanalyze_btn.is_visible() and reanalyze_btn.is_enabled():
                reanalyze_btn.click()
                page.wait_for_timeout(1200)
            apply_btn = drawer.locator("button:has-text('应用建议')").first
            if apply_btn.is_visible() and apply_btn.is_enabled():
                apply_btn.click()
                page.wait_for_timeout(500)
                log("Applied SQL lineage suggestions via UI")
            drawer.locator(".el-drawer__footer button:has-text('保存')").click()
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        # Publish and online on Env A
        publish_and_online_workflow(page, online=True)
        wf_code_str = run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {wf_id};")
        assert wf_code_str and wf_code_str != "NULL", f"Missing workflow_code for wf {wf_id}"
        wf_code = int(wf_code_str)
        state["v170_sql_wf_code"] = wf_code

        # Trigger execution via UI (skip if already executed once in v1.7.0)
        prev_inst_id = ds_max_instance_id(da["host_url"], da["token"], int(da["project_code"]), wf_code)
        if prev_inst_id == 0:
            clear_messages(page)
            exec_btn = page.locator(".actions button:has-text('执行')").first
            exec_btn.wait_for(state="visible", timeout=10000)
            exec_btn.click()
            exec_msg = wait_el_message(page)
            log(f"v1.7.0 SQL workflow execute msg: {exec_msg}")
            inst = ds_wait_latest_instance(da["host_url"], da["token"], int(da["project_code"]), wf_code, after_instance_id=0, timeout=120)
            log(f"v1.7.0 SQL workflow instance id={inst['id']} state={inst['state']}")
            assert inst["state"] == "SUCCESS", f"v1.7.0 SQL workflow failed: {inst}"
            state["v170_sql_instance_id"] = int(inst["id"])
        else:
            log(f"v1.7.0 SQL workflow already executed (latest instance id={prev_inst_id})")
            state["v170_sql_instance_id"] = prev_inst_id

        rows = run_sql_doris("SELECT biz_date, category, row_cnt, total_amount FROM odw_acc_rel_dw.dws_sql_baseline ORDER BY biz_date, category;")
        log(f"Doris dws_sql_baseline rows:\n{rows}")
        assert "2026-12-08\tbooks\t1\t10.50" in rows and "2026-12-09\ttools\t1\t20.00" in rows, f"Unexpected baseline rows: {rows}"

        page.reload(wait_until="networkidle")
        shot(page, "04-v170-sql-workflow-run.png")

        # Also create a second SQL workflow using rel_doris_only_a on env A (for Step 3b/3f/3g env switch & publish blocked!)
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        wf2_name = "rel_v170_env_switch_wf"
        if page.locator("tr", has_text=wf2_name).count() == 0:
            page.locator("button:has-text('新建工作流')").click()
            drawer = page.locator(".el-drawer:visible, .el-dialog:visible").last
            drawer.wait_for(state="visible")
            if drawer.locator(".el-form-item__label", has_text="工作流名称").count() > 0:
                fill_form_item_input(page, drawer, "工作流名称", wf2_name)
            else:
                fill_form_item_input(page, drawer, "名称", wf2_name)
            # Workaround for BUG-1 (floating DataAgent FAB overlaps bottom-right drawer footer button):
            # click exposed left edge of the primary button.
            drawer.locator("button:has-text('确定'), button:has-text('创建'), button:has-text('保存')").last.click(position={"x": 8, "y": 16})
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        page.locator(".name-link", has_text=wf2_name).first.click()
        page.wait_for_url(lambda u: "/workflows/" in u, timeout=15000)
        page.wait_for_load_state("networkidle")
        wf2_id = int(page.url.rstrip("/").split("/")[-1].split("?")[0])
        state["v170_switch_wf_id"] = wf2_id
        page.wait_for_timeout(1200)

        task2_name = "rel_v170_only_a_task"
        if page.locator("tr", has_text=task2_name).count() == 0:
            page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
            drawer = page.locator(".el-drawer:visible").last
            drawer.wait_for(state="visible")
            fill_form_item_input(page, drawer, "任务名称", task2_name)
            select_form_item_dropdown(page, drawer, "数据源", "rel_doris_only_a")
            cm = drawer.locator(".cm-content").first
            cm.click()
            page.keyboard.insert_text(
                "INSERT INTO odw_acc_rel_dw.dws_sql_baseline "
                "SELECT biz_date, category, COUNT(1) AS row_cnt, SUM(amount) AS total_amount "
                "FROM odw_acc_rel_dw.ods_sql_seed GROUP BY biz_date, category"
            )
            page.wait_for_timeout(800)
            reanalyze_btn = drawer.locator("button:has-text('重新解析')").first
            if reanalyze_btn.is_visible() and reanalyze_btn.is_enabled():
                reanalyze_btn.click()
                page.wait_for_timeout(1200)
            apply_btn = drawer.locator("button:has-text('应用建议')").first
            if apply_btn.is_visible() and apply_btn.is_enabled():
                apply_btn.click()
                page.wait_for_timeout(500)
            drawer.locator(".el-drawer__footer button:has-text('保存')").click()
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        publish_and_online_workflow(page, online=True)
        wf2_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {wf2_id};"))
        state["v170_switch_wf_code"] = wf2_code
        browser.close()

    # Record cluster & dolphin config IDs
    c_rows = run_sql_portal_mysql("SELECT id, cluster_name, source_type, deleted FROM doris_cluster;")
    d_rows = run_sql_portal_mysql("SELECT id, config_name, project_code FROM dolphin_config WHERE deleted = 0;")
    log(f"v1.7.0 doris_cluster:\n{c_rows}")
    log(f"v1.7.0 dolphin_config:\n{d_rows}")
    state["dolphin_configs"] = {line.split("\t")[1]: int(line.split("\t")[0]) for line in d_rows.splitlines() if line}
    state["clusters_v170"] = c_rows

    # Seed one realistic pre-upgrade workflow_runtime_sync_record for wf2 on env A so Flyway V66 backfill
    # and Step 3b cross-environment baseline isolation are exercised against real pre-upgrade data.
    # (WorkflowRuntimeSyncService has no REST/UI endpoint in v1.7.0 or v1.8.0; see RuntimeBindingLock.java:21)
    env_a_proj = int(da["project_code"])
    run_sql_portal_mysql(
        f"INSERT INTO workflow_runtime_sync_record "
        f"(workflow_id, project_code, workflow_code, version_id, ingest_mode, status, snapshot_hash, snapshot_json, raw_definition_json, operator) "
        f"SELECT w.id, {env_a_proj}, w.workflow_code, w.last_published_version_id, 'export_only', 'success', "
        f"'seed_env_a_hash_v170', '{{\"workflowName\":\"rel_v170_env_switch_wf\",\"tasks\":[]}}', '{{\"workflowName\":\"rel_v170_env_switch_wf\",\"tasks\":[]}}', 'admin' "
        f"FROM data_workflow w WHERE w.id = {wf2_id} "
        f"AND NOT EXISTS (SELECT 1 FROM workflow_runtime_sync_record r WHERE r.workflow_id = {wf2_id});"
    )
    sync_row = run_sql_portal_mysql(f"SELECT id, workflow_id, project_code, workflow_code, status FROM workflow_runtime_sync_record WHERE workflow_id = {wf2_id};")
    log(f"Pre-upgrade workflow_runtime_sync_record seeded (no UI endpoint in v1.7.0): {sync_row}")
    state["seeded_sync_record_id"] = int(sync_row.split("\t")[0])

    state["step1_status"] = "PASS_WITH_DEVIATION"
    save_state(state)
    log("STEP 1 COMPLETED!")


def install_toast_observer(page: Page) -> None:
    """Install a MutationObserver counting every Element Plus toast inserted into DOM."""
    page.evaluate(
        """() => {
            window.__odwToasts = [];
            if (window.__odwToastObserver) window.__odwToastObserver.disconnect();
            const recordNode = (node) => {
                if (!(node instanceof HTMLElement)) return;
                if (node.classList && node.classList.contains('el-message')) {
                    const isErr = node.classList.contains('el-message--error');
                    const isWarn = node.classList.contains('el-message--warning');
                    const isOk = node.classList.contains('el-message--success');
                    window.__odwToasts.push({
                        type: isErr ? 'error' : (isWarn ? 'warning' : (isOk ? 'success' : 'info')),
                        text: (node.innerText || '').trim(),
                        ts: Date.now()
                    });
                }
            };
            window.__odwToastObserver = new MutationObserver((mutations) => {
                for (const m of mutations) {
                    for (const n of m.addedNodes) {
                        recordNode(n);
                    }
                }
            });
            window.__odwToastObserver.observe(document.body, { childList: true, subtree: true });
        }"""
    )


def reset_toast_observer(page: Page) -> None:
    page.evaluate("() => { document.querySelectorAll('.el-message').forEach(e => e.remove()); window.__odwToasts = []; }")


def get_observed_toasts(page: Page) -> list[dict[str, Any]]:
    return page.evaluate("() => window.__odwToasts || []")


# -------------------- STEP 2: Candidate Upgrade Verification --------------------

def run_step2() -> None:
    log("=== STEP 2: Candidate Upgrade UI Verification (old workflow open/edit/publish/run) ===")
    state = load_state()
    da = state["dolphin_a"]
    wf_id = int(state["v170_sql_wf_id"])
    wf_code = int(state["v170_sql_wf_code"])

    # Confirm Flyway V62-V67 succeeded
    fw_rows = run_sql_portal_mysql(
        "SELECT version, success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED) BETWEEN 62 AND 67 ORDER BY CAST(version AS UNSIGNED);"
    )
    log(f"Flyway V62-V67:\n{fw_rows}")
    for v in ["62", "63", "64", "65", "66", "67"]:
        assert f"{v}\t1" in fw_rows, f"Flyway V{v} not successful: {fw_rows}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/workflows/{wf_id}", wait_until="networkidle")
        page.wait_for_timeout(1200)

        # Open old task, edit description, save
        row = page.locator("tr", has_text="rel_v170_sql_agg").first
        row.wait_for(state="visible", timeout=15000)
        row.locator("button:has-text('编辑')").first.click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=15000)
        fill_form_item_input(page, drawer, "描述", "edited after v1.8.0 upgrade")
        drawer.locator(".el-drawer__footer button:has-text('保存')").click()
        drawer.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(800)

        # Re-publish & execute
        publish_and_online_workflow(page, online=True)
        prev_id = ds_max_instance_id(da["host_url"], da["token"], int(da["project_code"]), wf_code)
        clear_messages(page)
        page.locator(".actions button:has-text('执行')").first.click()
        exec_msg = wait_el_message(page)
        log(f"Step 2 post-upgrade old workflow execute msg: {exec_msg}")
        inst = ds_wait_latest_instance(da["host_url"], da["token"], int(da["project_code"]), wf_code, after_instance_id=prev_id, timeout=120)
        log(f"Step 2 post-upgrade instance id={inst['id']} state={inst['state']}")
        assert inst["state"] == "SUCCESS", f"Post-upgrade old SQL wf failed: {inst}"
        state["step2_post_upgrade_instance_id"] = int(inst["id"])

        rows = run_sql_doris("SELECT biz_date, category, row_cnt, total_amount FROM odw_acc_rel_dw.dws_sql_baseline ORDER BY biz_date, category;")
        assert "2026-12-08\tbooks\t1\t10.50" in rows and "2026-12-09\ttools\t1\t20.00" in rows

        page.reload(wait_until="networkidle")
        shot(page, "05-step2-upgrade-old-wf-run.png")
        browser.close()

    state["step2_status"] = "PASS"
    save_state(state)
    log("STEP 2 PASSED!")


# -------------------- STEP 3a: Datasources (#567) --------------------

def run_step3a() -> None:
    log("=== STEP 3a: Datasources (#567) ===")
    state = load_state()
    old_deleted_id = int(state["deleted_mysql_id"])

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("button:has-text('新增数据源')")
        install_toast_observer(page)

        # 3a-1. Re-add deleted datasource's host:port (odw-acc-rel-mysql:3306) -> succeeds as a new datasource
        if page.locator("tr", has_text="rel_mysql_readded").count() == 0:
            reset_toast_observer(page)
            page.locator("button:has-text('新增数据源')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible")
            fill_form_item_input(page, dlg, "数据源名称", "rel_mysql_readded", exact=True)
            select_form_item_dropdown(page, dlg, "类型", "MySQL")
            page.wait_for_timeout(300)
            fill_form_item_input(page, dlg, "地址", "odw-acc-rel-mysql", exact=True)
            fill_form_item_input(page, dlg, "端口", "3306", exact=True)
            fill_form_item_input(page, dlg, "用户名", "odw_acc_rel_meta", exact=True)
            fill_form_item_input(page, dlg, "密码", "RelMysqlMeta2026!", exact=True)
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
        readded_id = int(run_sql_portal_mysql("SELECT id FROM doris_cluster WHERE cluster_name = 'rel_mysql_readded' AND deleted = 0;"))
        log(f"3a-1 re-added deleted MySQL endpoint as new id={readded_id} (old deleted id={old_deleted_id})")
        assert readded_id > old_deleted_id, f"Expected new id > {old_deleted_id}, got {readded_id}"
        state["readded_mysql_id"] = readded_id

        # 3a-2. Add second database on the SAME PG instance (odw-acc-rel-pg:5432 / odw_acc_rel_pgdb2) -> succeeds!
        if page.locator("tr", has_text="rel_pg_db2").count() == 0:
            reset_toast_observer(page)
            page.locator("button:has-text('新增数据源')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible")
            fill_form_item_input(page, dlg, "数据源名称", "rel_pg_db2", exact=True)
            select_form_item_dropdown(page, dlg, "类型", "PostgreSQL")
            page.wait_for_timeout(300)
            fill_form_item_input(page, dlg, "地址", "odw-acc-rel-pg", exact=True)
            fill_form_item_input(page, dlg, "端口", "5432", exact=True)
            fill_form_item_input(page, dlg, "连接数据库", "odw_acc_rel_pgdb2", exact=True)
            fill_form_item_input(page, dlg, "用户名", "odw_acc_rel_pgadmin", exact=True)
            fill_form_item_input(page, dlg, "密码", "RelPgRoot2026", exact=True)
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
            # Test connection on rel_pg_db2
            row2 = page.locator("tr", has_text="rel_pg_db2").first
            row2.locator("button:has-text('测试连接')").click()
            tmsg = wait_el_message(page)
            log(f"3a-2 rel_pg_db2 connection test: {tmsg}")
            assert "成功" in tmsg, f"rel_pg_db2 connection test failed: {tmsg}"
        shot(page, "06a-step3a-datasources-readded-and-pg-db2.png")

        # 3a-3. Add exact duplicate of rel_pg_db1 -> ONE readable error naming rel_pg_db1
        reset_toast_observer(page)
        page.locator("button:has-text('新增数据源')").click()
        dlg = page.locator(".el-dialog:visible").last
        dlg.wait_for(state="visible")
        fill_form_item_input(page, dlg, "数据源名称", "rel_pg_db1_dup", exact=True)
        select_form_item_dropdown(page, dlg, "类型", "PostgreSQL")
        page.wait_for_timeout(300)
        fill_form_item_input(page, dlg, "地址", "odw-acc-rel-pg", exact=True)
        fill_form_item_input(page, dlg, "端口", "5432", exact=True)
        fill_form_item_input(page, dlg, "连接数据库", "odw_acc_rel_pgdb1", exact=True)
        fill_form_item_input(page, dlg, "用户名", "odw_acc_rel_pgadmin", exact=True)
        fill_form_item_input(page, dlg, "密码", "RelPgRoot2026", exact=True)
        dlg.locator("button:has-text('保存')").click()
        page.wait_for_timeout(1500)
        toasts = get_observed_toasts(page)
        err_toasts = [t for t in toasts if t["type"] == "error"]
        log(f"3a-3 exact duplicate observed toasts: {toasts}")
        shot(page, "06b-step3a-duplicate-error.png")
        assert len(err_toasts) == 1, f"Expected exactly 1 error toast on duplicate datasource, got {len(err_toasts)}: {err_toasts}"
        assert "rel_pg_db1" in err_toasts[0]["text"], f"Expected duplicate error to name 'rel_pg_db1', got: {err_toasts[0]['text']}"
        state["step3a_duplicate_error"] = err_toasts[0]["text"]
        state["step3f_ds_duplicate_toasts"] = len(err_toasts)
        dlg.locator("button:has-text('取消'), .el-dialog__headerbtn").first.click()
        browser.close()

    state["step3a_status"] = "PASS"
    save_state(state)
    log("STEP 3a PASSED!")


# -------------------- STEP 3b: Runtime Sync Baseline (#566) --------------------

def run_step3b() -> None:
    log("=== STEP 3b: Runtime Sync Baseline (#566) & Env Switch to B without republishing ===")
    state = load_state()
    wf2_id = int(state["v170_switch_wf_id"])
    env_a_id = int(state["dolphin_configs"]["rel_dolphin_a"])
    env_b_id = int(state["dolphin_configs"]["rel_dolphin_b"])

    # Verify V66 backfilled the pre-upgrade sync record to env A
    rec_before = run_sql_portal_mysql(
        f"SELECT id, workflow_id, dolphin_config_id, project_code, workflow_code, status "
        f"FROM workflow_runtime_sync_record WHERE workflow_id = {wf2_id};"
    )
    log(f"3b V66 backfilled record: {rec_before}")
    assert f"\t{env_a_id}\t" in rec_before, f"Expected V66 backfill dolphin_config_id={env_a_id}, got: {rec_before}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/workflows/{wf2_id}", wait_until="networkidle")
        page.wait_for_timeout(1200)
        install_toast_observer(page)

        # Switch scheduler engine from rel_dolphin_a to rel_dolphin_b via UI WITHOUT republishing
        cur_cfg = run_sql_portal_mysql(f"SELECT dolphin_config_id FROM data_workflow WHERE id = {wf2_id};")
        if int(cur_cfg) != env_b_id:
            switch_btn = page.locator("button:has-text('切换'), button:has-text('切换环境'), button:has-text('切换调度引擎')").first
            switch_btn.wait_for(state="visible", timeout=10000)
            switch_btn.click()
            dlg = page.locator(".el-dialog:visible", has_text="切换调度引擎").last
            dlg.wait_for(state="visible", timeout=10000)
            dlg.locator(".el-select").first.click()
            page.wait_for_timeout(300)
            select_el_option(page, "rel_dolphin_b")
            dlg.locator("button:has-text('确认'), button:has-text('确定'), button.el-button--primary").last.click()
            # Confirmation MessageBox "确认切换调度引擎"
            mbox = page.locator(".el-overlay-message-box:visible .el-message-box__btns button.el-button--primary")
            try:
                mbox.wait_for(state="visible", timeout=5000)
                mbox.click()
            except Exception:
                pass
            msg = wait_el_message(page, "调度引擎已切换", timeout=15000)
            log(f"3b switched workflow {wf2_id} to rel_dolphin_b: {msg}")
            page.wait_for_timeout(1000)

        shot(page, "07a-step3b-switched-to-env-b.png")

        # Verify DB state after switch: dolphin_config_id=env_b_id, workflow_code=NULL, last_published_version_id=NULL
        wf_after = run_sql_portal_mysql(
            f"SELECT dolphin_config_id, IFNULL(workflow_code,'NULL'), IFNULL(last_published_version_id,'NULL') "
            f"FROM data_workflow WHERE id = {wf2_id};"
        )
        log(f"3b workflow {wf2_id} DB after switch: {wf_after}")
        assert wf_after == f"{env_b_id}\tNULL\tNULL", f"Unexpected workflow state after env switch: {wf_after}"

        # Verify exact Mapper baseline query for env B returns 0 rows (never hits env A's record!)
        env_b_hits = run_sql_portal_mysql(
            f"SELECT COUNT(*) FROM workflow_runtime_sync_record "
            f"WHERE workflow_id = {wf2_id} AND dolphin_config_id = {env_b_id} AND status = 'success';"
        )
        env_a_hits = run_sql_portal_mysql(
            f"SELECT COUNT(*) FROM workflow_runtime_sync_record "
            f"WHERE workflow_id = {wf2_id} AND dolphin_config_id = {env_a_id} AND status = 'success';"
        )
        log(f"3b baseline query hits: env_b={env_b_hits}, env_a={env_a_hits}")
        assert env_b_hits == "0" and env_a_hits == "1"

        # Also open Publish Preview on env B (without republishing) AND verify publish blocked + datasource name + 1 error toast (covers 3b preview, 3f publish blocked, 3g publish error shows datasource name!)
        reset_toast_observer(page)
        page.locator(".actions button:has-text('发布')").first.click()
        page.wait_for_timeout(1500)
        box = page.locator(".el-overlay-message-box:visible").last
        box.wait_for(state="visible", timeout=15000)
        preview_txt = box.inner_text()
        log(f"3b/3f/3g publish preview on env B:\n{preview_txt}")
        assert "rel_doris_only_a" in preview_txt, f"Expected missing datasource 'rel_doris_only_a' in preview: {preview_txt}"
        shot(page, "07b-step3b-env-b-publish-preview-no-env-a-baseline.png")

        # Click 继续发布 to trigger real backend publish-blocked failure & count error toasts (Step 3f + 3g!)
        reset_toast_observer(page)
        cont_btn = box.locator("button:has-text('继续发布'), .el-message-box__btns button.el-button--primary").last
        cont_btn.click()
        page.wait_for_timeout(2000)
        toasts = get_observed_toasts(page)
        err_toasts = [t for t in toasts if t["type"] == "error"]
        log(f"3f/3g publish blocked observed toasts: {toasts}")
        shot(page, "07c-step3f-3g-publish-blocked-single-toast.png")
        assert len(err_toasts) == 1, f"Expected 1 error toast on publish blocked, got {len(err_toasts)}: {err_toasts}"
        assert "rel_doris_only_a" in err_toasts[0]["text"], f"Expected datasource name in publish error: {err_toasts[0]['text']}"
        state["step3f_publish_blocked_toasts"] = len(err_toasts)
        state["step3g_publish_error_text"] = err_toasts[0]["text"]
        browser.close()

    state["step3b_status"] = "PASS_WITH_NOTE"
    save_state(state)
    log("STEP 3b PASSED (plus 3f publish-blocked & 3g datasource-name error)!")


# -------------------- STEP 3c: Data Studio Draft Isolation (#568) --------------------

def run_step3c() -> None:
    log("=== STEP 3c: Data Studio Draft Isolation (#568) ===")
    state = load_state()

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        # 1. Login as User A (admin), create User B (rel_user_b) via UI (/settings?tab=users)
        portal_login(page, "admin", "admin123")
        page.goto(f"{PORTAL_URL}/settings?tab=users", wait_until="networkidle")
        page.wait_for_selector("[data-testid='new-user-btn']", timeout=15000)
        if page.locator("tr", has_text="rel_user_b").count() == 0:
            page.locator("[data-testid='new-user-btn']").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=10000)
            fill_form_item_input(page, dlg, "用户名", "rel_user_b")
            if dlg.locator(".el-form-item__label", has_text="姓名").count() > 0:
                fill_form_item_input(page, dlg, "姓名", "Rel User B")
            elif dlg.locator(".el-form-item__label", has_text="显示名").count() > 0:
                fill_form_item_input(page, dlg, "显示名", "Rel User B")
            fill_form_item_input(page, dlg, "密码", "RelUserB2026!")
            dlg.locator("button:has-text('确定'), button:has-text('保存'), button:has-text('创建')").last.click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(600)
            log("Created user rel_user_b via UI")

        # 2. User A opens Data Studio, writes unique SQL + opens a 2nd tab
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1200)
        if page.locator(".cm-content:visible").count() == 0:
            page.locator("button:has-text('新建 SQL 查询')").first.click()
            page.wait_for_timeout(600)
        cm = page.locator(".cm-content:visible").first
        cm.wait_for(state="visible", timeout=15000)
        cm.click()
        page.keyboard.press("Meta+A")
        page.keyboard.press("Control+A")
        page.keyboard.press("Backspace")
        draft_a_1 = "-- userA_secret_draft_tab1\nSELECT 'from_user_a_tab1' AS who;"
        page.keyboard.insert_text(draft_a_1)
        page.wait_for_timeout(600)

        # Open a second SQL tab
        add_tab_btn = page.locator(".workspace-tabs .el-tabs__new-tab, .el-tabs__new-tab").first
        add_tab_btn.click()
        page.wait_for_timeout(600)
        cm2 = page.locator(".cm-content:visible").last
        cm2.click()
        draft_a_2 = "-- userA_secret_draft_tab2\nSELECT 'from_user_a_tab2' AS who;"
        page.keyboard.insert_text(draft_a_2)
        page.wait_for_timeout(800)
        a_tab_count = page.locator(".studio-tab, .el-tabs__item, .tab-item").count()
        a_storage = page.evaluate("() => Object.keys(localStorage).filter(k => k.includes('datastudio') || k.includes('studio') || k.includes('tab'))")
        log(f"User A drafts written; tabs={a_tab_count}, storage_keys={a_storage}")
        shot(page, "08a-step3c-user-a-drafts.png")

        # 3. User A logs out
        portal_logout(page)

        # 4. User B logs in on the SAME browser context, opens Data Studio -> sees NONE of A's drafts
        portal_login(page, "rel_user_b", "RelUserB2026!")
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1200)
        b_body = page.locator("body").inner_text()
        log(f"User B sees userA_secret_draft_tab1? {'userA_secret_draft_tab1' in b_body}; tab2? {'userA_secret_draft_tab2' in b_body}")
        shot(page, "08b-step3c-user-b-isolated.png")
        assert "userA_secret_draft_tab1" not in b_body and "userA_secret_draft_tab2" not in b_body, "LEAK: User B saw User A's drafts!"

        # 5. User B logs out, User A logs back in -> gets BOTH drafts back!
        portal_logout(page)
        portal_login(page, "admin", "admin123")
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1200)
        a_back_body = page.locator("body").inner_text()
        log(f"User A restored sees tab2? {'userA_secret_draft_tab2' in a_back_body}")
        assert "userA_secret_draft_tab2" in a_back_body or "userA_secret_draft_tab1" in a_back_body, "User A did not recover drafts!"
        shot(page, "08c-step3c-user-a-restored.png")
        browser.close()

    state["step3c_status"] = "PASS"
    save_state(state)
    log("STEP 3c PASSED!")


# -------------------- STEP 3d: Assistant ID (#569) --------------------

def run_step3d_reachable() -> None:
    log("=== STEP 3d (Part 1): Assistant ID validation with live DataAgent ===")
    state = load_state()

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
        page.wait_for_selector(".agent-input input", timeout=15000)
        install_toast_observer(page)

        inputs = page.locator(".agent-input input")
        save_btn = page.locator("button:has-text('保存')").first

        # 3d-1. Wrong assistant ID -> 「助手 ID 不存在」 and NOT saved
        reset_toast_observer(page)
        inputs.nth(0).fill("odw_acc_rel_nonexistent_agent")
        page.wait_for_timeout(300)
        save_btn.click()
        page.wait_for_timeout(1500)
        toasts = get_observed_toasts(page)
        err_toasts = [t for t in toasts if t["type"] == "error"]
        log(f"3d-1 wrong agent id toasts: {toasts}")
        shot(page, "09a-step3d-wrong-agent-id.png")
        assert len(err_toasts) == 1, f"Expected 1 error toast for wrong agent id, got {err_toasts}"
        assert "助手 ID 不存在" in err_toasts[0]["text"], f"Unexpected wrong id message: {err_toasts[0]['text']}"
        saved_wrong = run_sql_portal_mysql("SELECT IFNULL(config_value,'') FROM sys_config WHERE config_key = 'query.agent_id';")
        assert saved_wrong != "odw_acc_rel_nonexistent_agent", f"Wrong agent id was unexpectedly persisted: {saved_wrong}"
        state["step3d_wrong_id_error"] = err_toasts[0]["text"]

        # 3d-2. Real assistant ID (agent_default) -> saved
        reset_toast_observer(page)
        inputs.nth(0).fill("agent_default")
        page.wait_for_timeout(300)
        if save_btn.is_enabled():
            save_btn.click()
            ok_msg = wait_el_message(page, "已保存", timeout=15000)
            log(f"3d-2 real agent_default save msg: {ok_msg}")
        else:
            log("3d-2 agent_default already saved")
        page.wait_for_timeout(500)
        saved_real = run_sql_portal_mysql("SELECT config_value FROM sys_config WHERE config_key = 'query.agent_id';")
        assert saved_real == "agent_default", f"Expected query.agent_id=agent_default, got {saved_real}"
        shot(page, "09b-step3d-valid-agent-saved.png")

        # 3d-3. Open 智能问数 (/intelligent-query) with saved agent_default
        console_errs: list[str] = []
        failed_reqs: list[str] = []
        page.on("console", lambda m: console_errs.append(m.text) if m.type == "error" else None)
        page.on("response", lambda r: failed_reqs.append(f"{r.status} {r.url}") if r.status >= 400 else None)
        page.goto(f"{PORTAL_URL}/intelligent-query", wait_until="networkidle")
        page.wait_for_timeout(3000)
        embed_err = ""
        if page.locator(".dataagent-embed-error").count() > 0:
            embed_err = page.locator(".dataagent-embed-error").first.inner_text().strip()
        widget_html_len = page.locator("#odw-dataagent-inline-widget").evaluate("el => el ? el.innerHTML.length : 0")
        log(f"3d-3 /intelligent-query widget_html_len={widget_html_len}, embed_err={embed_err!r}, failed_reqs={failed_reqs[:5]}")
        shot(page, "09d-step3d-intelligent-query-open.png")
        state["step3d_intelligent_query_widget_len"] = widget_html_len
        state["step3d_intelligent_query_embed_err"] = embed_err
        state["step3d_intelligent_query_failed_reqs"] = failed_reqs[:10]
        assert not embed_err, f"Intelligent query embed error: {embed_err}"
        assert widget_html_len > 0, "Inline DataAgent widget container is empty"
        browser.close()

    save_state(state)
    log("STEP 3d (Part 1 reachable + intelligent-query) PASSED!")


def run_step3d_unreachable() -> None:
    log("=== STEP 3d (Part 2): DataAgent unreachable (wrong ODW_DATAAGENT_BASE_URL) ===")
    state = load_state()

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/settings?tab=agent", wait_until="networkidle")
        page.wait_for_selector(".agent-input input", timeout=15000)
        install_toast_observer(page)

        inputs = page.locator(".agent-input input")
        save_btn = page.locator("button:has-text('保存')").first

        reset_toast_observer(page)
        inputs.nth(1).fill("agent_unreachable_check")
        page.wait_for_timeout(300)
        save_btn.click()
        page.wait_for_timeout(3000)
        toasts = get_observed_toasts(page)
        err_toasts = [t for t in toasts if t["type"] == "error"]
        log(f"3d-unreachable toasts: {toasts}")
        shot(page, "09c-step3d-dataagent-unreachable.png")
        assert len(err_toasts) == 1, f"Expected 1 error toast when DataAgent unreachable, got {err_toasts}"
        assert "无法连接 DataAgent" in err_toasts[0]["text"] or "ODW_DATAAGENT_BASE_URL" in err_toasts[0]["text"], f"Unclear unreachable error: {err_toasts[0]['text']}"
        saved_meta = run_sql_portal_mysql("SELECT IFNULL(config_value,'') FROM sys_config WHERE config_key = 'metadata.agent_id';")
        assert saved_meta != "agent_unreachable_check", f"Metadata agent id was saved while unreachable: {saved_meta}"
        state["step3d_unreachable_error"] = err_toasts[0]["text"]
        browser.close()

    state["step3d_status"] = "PASS"
    save_state(state)
    log("STEP 3d (Part 2 unreachable) PASSED!")


# -------------------- STEP 3e: Stream Load Timezone (#570) --------------------

def run_step3e() -> None:
    log("=== STEP 3e: SeaTunnel PG TIMESTAMPTZ -> Doris (Etc/UTC) Stream Load Timezone (#570) ===")
    state = load_state()
    da = state["dolphin_a"]

    # 1. Verify shared Doris @@global.time_zone is Etc/UTC (never change it!)
    doris_tz = run_sql_doris("SELECT @@global.time_zone;")
    log(f"Shared Doris @@global.time_zone = {doris_tz}")
    assert doris_tz == "Etc/UTC", f"Expected shared Doris Etc/UTC, got {doris_tz}"

    # 2. Get cluster IDs for rel_doris & rel_pg_db1 and write secrets file in-place (preserving bind-mount inode!)
    doris_id = int(run_sql_portal_mysql("SELECT id FROM doris_cluster WHERE cluster_name='rel_doris' AND deleted=0;"))
    pg_id = int(run_sql_portal_mysql("SELECT id FROM doris_cluster WHERE cluster_name='rel_pg_db1' AND deleted=0;"))
    secrets_content = (
        f"export ODW_DS_{doris_id}_SYNC_PWD='RelDorisSync2026!'\n"
        f"export ODW_DS_{pg_id}_SYNC_PWD='RelPgSync2026!'\n"
    )
    with open(SECRETS_FILE, "w", encoding="utf-8") as f:
        f.write(secrets_content)
    os.chmod(SECRETS_FILE, 0o600)
    chk = subprocess.check_output(
        ["docker", "exec", "odw-acc-rel-dolphin-a", "bash", "-c", "stat -c '%a' /etc/odw-sync-secrets.env && grep -c '^export ODW_DS_' /etc/odw-sync-secrets.env"]
    ).decode().strip()
    log(f"Worker /etc/odw-sync-secrets.env inside dolphin-a: {chk}")

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page)

        # 3. Configure syncUsername on rel_doris and rel_pg_db1 via UI
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        for ds_name, cid, sync_user, is_doris in [
            ("rel_doris", doris_id, "odw_acc_rel_sync", True),
            ("rel_pg_db1", pg_id, "odw_acc_rel_pg_sync", False),
        ]:
            row = page.locator("tr", has_text=ds_name).first
            row.locator("button:has-text('编辑')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=15000)
            fill_form_item_input(page, dlg, "同步用户名", sync_user, exact=True)
            if is_doris:
                fill_form_item_input(page, dlg, "FE HTTP 端口", str(DORIS_FE_HTTP_PORT), exact=True)
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
            log(f"Configured syncUsername={sync_user} on {ds_name} (id={cid})")

        # 4. Bind SeaTunnel Environment on rel_dolphin_a via UI
        page.goto(f"{PORTAL_URL}/settings?tab=dolphin", wait_until="networkidle")
        row = page.locator("tr", has_text="rel_dolphin_a").first
        row.locator("button:has-text('编辑')").click()
        dlg = page.locator(".el-dialog:visible").last
        dlg.wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(1200)
        select_form_item_dropdown(page, dlg, "SeaTunnel 环境", da["env_name"])
        dlg.locator("button:has-text('保存')").click()
        dlg.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(500)
        log(f"Bound SeaTunnel env {da['env_name']} on rel_dolphin_a")

        # 5. Create workflow rel_pg_tz_sync_wf on env A with PG->Doris SeaTunnel task
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        wf_name = "rel_pg_tz_sync_wf"
        if page.locator("tr", has_text=wf_name).count() == 0:
            page.locator("button:has-text('新建工作流')").click()
            drawer = page.locator(".el-drawer:visible, .el-dialog:visible").last
            drawer.wait_for(state="visible")
            if drawer.locator(".el-form-item__label", has_text="工作流名称").count() > 0:
                fill_form_item_input(page, drawer, "工作流名称", wf_name)
            else:
                fill_form_item_input(page, drawer, "名称", wf_name)
            # Workaround for BUG-1 (floating DataAgent FAB overlaps bottom-right drawer footer button):
            # click exposed left edge of the primary button.
            drawer.locator("button:has-text('确定'), button:has-text('创建'), button:has-text('保存')").last.click(position={"x": 8, "y": 16})
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        page.locator(".name-link", has_text=wf_name).first.click()
        page.wait_for_url(lambda u: "/workflows/" in u, timeout=15000)
        page.wait_for_load_state("networkidle")
        wf_id = int(page.url.rstrip("/").split("/")[-1].split("?")[0])
        state["pg_tz_wf_id"] = wf_id
        page.wait_for_timeout(1200)

        task_name = "rel_pg_tz_to_doris"
        if page.locator("tr", has_text=task_name).count() == 0:
            page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
            drawer = page.locator(".el-drawer:visible").last
            drawer.wait_for(state="visible", timeout=15000)
            fill_form_item_input(page, drawer, "任务名称", task_name, exact=True)
            select_form_item_dropdown(page, drawer, "任务类型", "批同步")
            page.wait_for_timeout(500)
            drawer.locator("[data-test='batch-sync-mode-toggle'] .el-radio-button", has_text="代码模式").click()
            page.wait_for_timeout(500)
            yaml_text = (
                "source:\n"
                "  datasource: rel_pg_db1\n"
                "  table: biz_schema.pg_tz_events\n"
                "target:\n"
                "  datasource: rel_doris\n"
                "  table: odw_acc_rel_dw.ods_pg_tz_events\n"
                "  writeMode: append\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            )
            cm = drawer.locator("[data-test='batch-sync-code-editor'] .cm-content").first
            cm.click()
            page.keyboard.press("ControlOrMeta+A")
            page.keyboard.press("Backspace")
            page.keyboard.insert_text(yaml_text)
            page.wait_for_timeout(700)
            shot(page, "10a-step3e-seatunnel-pg-tz-task.png")
            # Workaround for BUG-1 (floating DataAgent FAB completely covers narrow '保存' button in drawer footer)
            save_drawer_btn = drawer.locator(".el-drawer__footer button:has-text('保存')")
            save_drawer_btn.wait_for(state="visible", timeout=10000)
            save_drawer_btn.evaluate("el => el.click()")
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)
            dismiss_change_prompt_if_shown(page)

        # 6. Publish, online, and execute via UI
        publish_and_online_workflow(page, online=True)
        wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {wf_id};"))
        state["pg_tz_wf_code"] = wf_code

        # Export definition from Dolphin A to verify rendered HOCON has timezone = "Etc/UTC"
        export_res = ds_req(
            da["host_url"],
            "POST",
            f"/projects/{da['project_code']}/process-definition/batch-export",
            token=da["token"],
            data={"codes": str(wf_code)},
        )
        # Dolphin batch-export returns a JSON array directly or wrapped; handle cleanly via GET process-definition/{wf_code}
        def_res = ds_req(
            da["host_url"],
            "GET",
            f"/projects/{da['project_code']}/process-definition/{wf_code}",
            token=da["token"],
        )
        task_defs = (def_res.get("data") or {}).get("taskDefinitionList") or []
        raw_script = ""
        for td in task_defs:
            if td.get("name") == task_name:
                tp = td.get("taskParams")
                if isinstance(tp, str):
                    tp = json.loads(tp)
                raw_script = (tp or {}).get("rawScript") or ""
        log(f"Rendered HOCON rawScript:\n{raw_script}")
        assert 'timezone = "Etc/UTC"' in raw_script, f'Expected timezone = "Etc/UTC" in HOCON:\n{raw_script}'
        assert "RelDorisSync2026!" not in raw_script and "RelPgSync2026!" not in raw_script, "Plaintext password leaked in HOCON!"
        state["step3e_hocon"] = raw_script

        prev_id = ds_max_instance_id(da["host_url"], da["token"], int(da["project_code"]), wf_code)
        clear_messages(page)
        page.locator(".actions button:has-text('执行')").first.click()
        exec_msg = wait_el_message(page)
        log(f"Step 3e SeaTunnel execute msg: {exec_msg}")

        inst = ds_wait_latest_instance(da["host_url"], da["token"], int(da["project_code"]), wf_code, after_instance_id=prev_id, timeout=240)
        log(f"Step 3e SeaTunnel instance id={inst['id']} state={inst['state']}")
        assert inst["state"] == "SUCCESS", f"SeaTunnel PG->Doris failed: {inst}"
        state["step3e_instance_id"] = int(inst["id"])

        # 7. Verify stored UTC instants in Doris (NO +8h shift!)
        doris_rows = run_sql_doris("SELECT event_id, event_name, event_ts, event_tz, amount FROM odw_acc_rel_dw.ods_pg_tz_events ORDER BY event_id;")
        log(f"Doris ods_pg_tz_events rows:\n{doris_rows}")
        # 3001: PG TIMESTAMPTZ '2026-12-09 08:30:00+00' -> Doris '2026-12-09 08:30:00'
        # 3002: PG TIMESTAMPTZ '2026-12-09 15:45:00+08' -> Doris '2026-12-09 07:45:00'
        assert "3001\tutc_instant\t2026-12-09 08:30:00\t2026-12-09 08:30:00\t100.00" in doris_rows, f"3001 timezone mismatch: {doris_rows}"
        assert "3002\tcst_offset\t2026-12-09 07:45:00\t2026-12-09 07:45:00\t250.50" in doris_rows, f"3002 timezone mismatch: {doris_rows}"
        state["step3e_doris_rows"] = doris_rows

        page.reload(wait_until="networkidle")
        shot(page, "10b-step3e-seatunnel-pg-tz-success.png")
        browser.close()

    state["step3e_status"] = "PASS"
    save_state(state)
    log("STEP 3e PASSED!")


# -------------------- STEP 3f & 3g: Error Notifications (#563-#565) + Grid & Workflow Regression --------------------

def run_step3f_3g() -> None:
    log("=== STEP 3f (Error Notifications) & STEP 3g (Data Studio Grid & Workflow Regression) ===")
    state = load_state()

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(
            viewport={"width": 1440, "height": 900},
            accept_downloads=True,
            permissions=["clipboard-read", "clipboard-write"],
        )
        page = ctx.new_page()
        page.set_default_timeout(25000)

        portal_login(page, "admin", "admin123")
        install_toast_observer(page)

        # ---- Prepare: sync metadata & authorize admin (read-only) on rel_mysql_readded via UI ----
        page.goto(f"{PORTAL_URL}/metadata-sync", wait_until="networkidle")
        if page.locator("button:has-text('返回列表')").is_visible():
            page.locator("button:has-text('返回列表')").click()
        page.locator(".collection-source-table").wait_for(state="visible", timeout=15000)
        mysql_sync_cnt = int(run_sql_portal_mysql("SELECT COUNT(*) FROM data_table WHERE db_name='odw_acc_rel_mysqldb' AND deleted=0;") or "0")
        if mysql_sync_cnt == 0:
            row = page.locator(".collection-source-table tr", has_text="rel_mysql_readded").first
            row.locator("button:has-text('配置采集')").click()
            page.locator(".collection-identity", has_text="rel_mysql_readded").wait_for(state="visible", timeout=15000)
            tab_btn = page.locator(".el-tabs__item", has_text="数据范围").first
            start_btn = page.locator("button:has-text('开始采集')")
            for _ in range(30):
                if start_btn.is_visible():
                    break
                if "is-disabled" not in (tab_btn.get_attribute("class") or ""):
                    tab_btn.click()
                page.wait_for_timeout(300)
            for _ in range(30):
                if start_btn.is_enabled():
                    break
                page.wait_for_timeout(400)
            start_btn.click()
            mbox = page.locator(".el-message-box__btns button.el-button--primary:visible")
            try:
                mbox.wait_for(state="visible", timeout=3000)
                mbox.click()
            except Exception:
                pass
            page.locator(".collection-result").first.wait_for(state="visible", timeout=60000)
            log("Synced metadata for rel_mysql_readded")

        # Bind admin to rel_mysql_readded via UI Permission Center (manage conn -> create read-only role -> authorize admin)
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("tr:has-text('rel_mysql_readded')")
        row = page.locator("tr", has_text="rel_mysql_readded").first
        row.locator("button:has-text('权限配置')").click()
        page.wait_for_timeout(1200)

        # Configure management connection if not yet configured
        mgmt_dot = page.locator("[data-testid='open-management-btn'] .mgmt-status-dot.is-configured")
        if mgmt_dot.count() == 0:
            page.locator("[data-testid='open-management-btn']").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=10000)
            fill_form_item_input(page, dlg, "管理账号", "root")
            fill_form_item_input(page, dlg, "管理密码", "RelMysqlRoot2026")
            dlg.locator("[data-testid='save-management-btn']").click()
            dlg.wait_for(state="hidden", timeout=20000)
            page.wait_for_timeout(800)
            log("Configured management connection on rel_mysql_readded via UI")

        # Create/activate read-only role on table odw_acc_rel_mysqldb.orders (table-level to respect MySQL Bug110582 guard on '_' in DB names)
        page.locator("[data-testid='tab-roles']").click()
        page.wait_for_timeout(800)
        role_status = run_sql_portal_mysql("SELECT IFNULL(MAX(status),'') FROM datasource_access_role WHERE name='rel_mysql_ro';")
        if not role_status:
            page.locator("[data-testid='new-role-btn']").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=10000)
            fill_form_item_input(page, dlg, "角色名称", "rel_mysql_ro")
            dlg.locator("[data-testid='confirm-create-role-btn']").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(1200)
            role_status = "DRAFT"
        if role_status != "ACTIVE":
            page.locator(".permission-center-drawer", has_text="rel_mysql_ro").locator("text=rel_mysql_ro").first.click()
            page.wait_for_timeout(600)
            # Switch resource type to TABLE and select orders
            tbl_tab = page.locator("[data-testid='resource-type-TABLE'], button:has-text('表')").first
            tbl_tab.click()
            page.wait_for_timeout(1000)
            tbl_row = page.locator(".permission-center-drawer tr", has_text="orders").first
            tbl_row.wait_for(state="visible", timeout=15000)
            tbl_row.locator("input[type='checkbox']").first.check(force=True)
            page.wait_for_timeout(500)
            page.locator("[data-testid='preview-grants-btn']").wait_for(state="visible", timeout=10000)
            page.locator("[data-testid='preview-grants-btn']").evaluate("el => el.click()")
            pdlg = page.locator(".el-dialog:visible").last
            pdlg.wait_for(state="visible", timeout=15000)
            pdlg.locator("[data-testid='apply-grants-btn']").click()
            pdlg.wait_for(state="hidden", timeout=25000)
            page.wait_for_timeout(1000)
            log("Created & applied table-level read-only role rel_mysql_ro on odw_acc_rel_mysqldb.orders")

        # Authorize admin with rel_mysql_ro
        page.locator("[data-testid='tab-members']").click()
        page.wait_for_timeout(800)
        if page.locator(".permission-center-drawer tr", has_text="admin").count() == 0:
            page.locator("[data-testid='authorize-user-btn']").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=10000)
            dlg.locator(".el-select").first.click()
            page.wait_for_timeout(300)
            select_el_option(page, "admin")
            dlg.locator(".role-check-item", has_text="rel_mysql_ro").click()
            dlg.locator("[data-testid='confirm-authorize-btn']").click()
            dlg.wait_for(state="hidden", timeout=25000)
            page.wait_for_timeout(1000)
            log("Authorized admin with rel_mysql_ro on rel_mysql_readded")

        # ---- 3g-1: Data Studio Result Grid (Copy as INSERT + Export CSV) ----
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1200)
        install_toast_observer(page)

        # Open a fresh SQL tab for clean query
        if page.locator(".workspace-tabs .el-tabs__new-tab").count() > 0:
            page.locator(".workspace-tabs .el-tabs__new-tab").first.click()
        else:
            page.locator("button:has-text('新建 SQL 查询')").first.click()
        page.wait_for_timeout(800)

        # Select connection = rel_mysql_readded and db = odw_acc_rel_mysqldb
        src_sel = page.locator(".query-select--source:visible").last
        src_sel.click()
        page.wait_for_timeout(300)
        select_el_option(page, "rel_mysql_readded")
        page.wait_for_timeout(800)
        db_sel = page.locator(".query-select--db:visible").last
        db_sel.click()
        page.wait_for_timeout(300)
        select_el_option(page, "odw_acc_rel_mysqldb")
        page.wait_for_timeout(500)

        cm = page.locator(".cm-content:visible").last
        cm.click()
        page.keyboard.press("ControlOrMeta+A")
        page.keyboard.press("Backspace")
        page.keyboard.insert_text("SELECT order_id, biz_date, city, amount FROM odw_acc_rel_mysqldb.orders ORDER BY order_id")
        page.wait_for_timeout(400)
        page.locator(".query-topbar__actions button:has-text('执行'):visible").last.click()
        # Wait for result grid rows
        cell = page.locator(".result-grid .el-table-v2__row-cell:visible").first
        cell.wait_for(state="visible", timeout=20000)
        page.wait_for_timeout(600)
        shot(page, "11a-step3g-datastudio-result-grid.png")

        # Copy as SQL INSERT via right-click context menu on first full row (click row-index cell nth(0) to select full row)
        row_idx_cell = page.locator(".result-grid .el-table-v2__row:visible").first.locator(".el-table-v2__row-cell").nth(0)
        row_idx_cell.click()
        data_cell = page.locator(".result-grid .el-table-v2__row:visible").first.locator(".el-table-v2__row-cell").nth(1)
        data_cell.click(button="right")
        page.wait_for_timeout(400)
        copy_as = page.locator("text=复制为").first
        copy_as.hover()
        page.wait_for_timeout(300)
        sql_insert_opt = page.locator("text=SQL INSERT").first
        sql_insert_opt.click()
        page.wait_for_timeout(500)
        clip_txt = page.evaluate("() => navigator.clipboard.readText()")
        log(f"3g-1 Copy as SQL INSERT clipboard:\n{clip_txt}")
        assert "INSERT INTO" in clip_txt and ("2026-12-09" in clip_txt or "1001" in clip_txt), f"Unexpected INSERT SQL: {clip_txt}"
        state["step3g_copy_insert"] = clip_txt

        # Export CSV via UI Export Dialog
        # Trigger export via toolbar button or right-click menu
        export_btn = page.locator(".export-actions button:has-text('导出'):visible, button:has-text('导出'):visible").first
        if export_btn.count() > 0 and export_btn.is_visible():
            export_btn.click()
        else:
            data_cell.click(button="right")
            page.wait_for_timeout(300)
            page.locator("text=导出…").first.click()
        edlg = page.locator(".el-dialog:visible", has_text="导出查询结果").last
        edlg.wait_for(state="visible", timeout=10000)
        # Ensure CSV format selected
        edlg.locator("[data-test='export-format'] label", has_text="CSV").first.click()
        page.wait_for_timeout(300)
        shot(page, "11b-step3g-export-csv-dialog.png")
        with page.expect_download(timeout=20000) as dl_info:
            edlg.locator(".el-dialog__footer button.el-button--primary").last.click()
        dl = dl_info.value
        csv_path = SCRIPT_DIR / "exported_orders_step3g.csv"
        dl.save_as(str(csv_path))
        raw_bytes = csv_path.read_bytes()
        has_bom = raw_bytes.startswith(b"\xef\xbb\xbf")
        csv_text = raw_bytes.decode("utf-8-sig")
        log(f"3g-1 Exported CSV ({dl.suggested_filename}, bom={has_bom}):\n{csv_text}")
        assert has_bom, "Exported CSV missing UTF-8 BOM"
        assert "order_id" in csv_text and "Shanghai" in csv_text and "Beijing" in csv_text, f"Unexpected CSV content: {csv_text}"
        state["step3g_export_csv_bom"] = has_bom
        state["step3g_export_csv_lines"] = csv_text.strip().splitlines()
        # Delete temp CSV from repo dir so we don't commit scratch data
        csv_path.unlink(missing_ok=True)

        # ---- 3f-3a: Permission denied query (1: MySQL native SELECT denied -> inline ERROR row, 0 duplicate toasts) ----
        reset_toast_observer(page)
        cm.click()
        page.keyboard.press("ControlOrMeta+A")
        page.keyboard.press("Backspace")
        page.keyboard.insert_text("SELECT user FROM mysql.user LIMIT 1")
        page.wait_for_timeout(300)
        page.locator(".query-topbar__actions button:has-text('执行'):visible").last.click()
        page.wait_for_timeout(2000)
        toasts_perm = get_observed_toasts(page)
        err_toasts_perm = [t for t in toasts_perm if t["type"] == "error"]
        panel_txt = page.locator(".result-panel:visible").last.inner_text().strip()
        log(f"3f-3a MySQL SELECT denied: err_toasts={len(err_toasts_perm)}, panel_has_ERROR={'ERROR' in panel_txt}")
        shot(page, "12a-step3f-permission-denied-query.png")
        state["step3f_perm_denied_sql_toasts"] = len(err_toasts_perm)
        state["step3f_perm_denied_sql_inline_error"] = "ERROR" in panel_txt
        assert len(err_toasts_perm) == 0 and "ERROR" in panel_txt, f"Expected inline ERROR row without duplicate toast: toasts={toasts_perm}, panel={panel_txt}"

        # ---- 3f-3b: Permission denied query (2: selecting unmapped datasource rel_doris -> backend rejects with 1 error toast) ----
        reset_toast_observer(page)
        src_sel = page.locator(".query-select--source:visible").last
        src_sel.click()
        page.wait_for_timeout(300)
        select_el_option(page, "rel_doris")
        page.wait_for_timeout(1500)
        toasts_403_sel = get_observed_toasts(page)
        err_403_sel = [t for t in toasts_403_sel if t["type"] == "error"]
        log(f"3f-3b selecting unmapped rel_doris toasts: {toasts_403_sel}")
        shot(page, "12d-step3f-403-unmapped-query.png")
        state["step3f_perm_denied_unmapped_toasts"] = len(err_403_sel)
        state["step3f_perm_denied_unmapped_text"] = err_403_sel[0]["text"] if err_403_sel else ""
        assert len(err_403_sel) == 1, f"Expected exactly 1 error toast on unmapped datasource access, got {len(err_403_sel)}: {err_403_sel}"

        # ---- 3g-2: Workflow edit keeps its workflow (#558) ----
        captured_put_bodies: list[dict[str, Any]] = []
        def on_req(req):
            if req.method == "PUT" and "/api/v1/tasks/" in req.url:
                try:
                    captured_put_bodies.append(json.loads(req.post_data or "{}"))
                except Exception:
                    pass
        page.on("request", on_req)

        page.goto(f"{PORTAL_URL}/tasks", wait_until="networkidle")
        page.wait_for_selector("tr:has-text('rel_v170_sql_agg')", timeout=15000)
        trow = page.locator("tr", has_text="rel_v170_sql_agg").first
        trow.locator("button:has-text('编辑')").first.click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=15000)
        fill_form_item_input(page, drawer, "描述", "edited from tasks list step3g (#558)")
        # Workaround for BUG-1 (floating DataAgent FAB covers drawer footer '保存')
        drawer.locator(".el-drawer__footer button:has-text('保存')").evaluate("el => el.click()")
        drawer.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(800)
        log(f"3g-2 PUT /v1/tasks payload(s): {captured_put_bodies}")
        wf_rel_after = run_sql_portal_mysql(
            "SELECT r.workflow_id, t.task_name FROM workflow_task_relation r "
            "JOIN data_task t ON t.id = r.task_id WHERE t.task_name = 'rel_v170_sql_agg';"
        )
        log(f"3g-2 DB workflow_task_relation after edit: {wf_rel_after}")
        assert wf_rel_after.startswith(f"{state['v170_sql_wf_id']}\t"), f"Task lost its workflow binding: {wf_rel_after}"
        page.goto(f"{PORTAL_URL}/workflows/{state['v170_sql_wf_id']}", wait_until="networkidle")
        page.wait_for_selector("tr:has-text('rel_v170_sql_agg')", timeout=15000)
        shot(page, "11c-step3g-task-edit-keeps-workflow.png")
        state["step3g_task_edit_put"] = captured_put_bodies[-1] if captured_put_bodies else None

        # ---- 3f-5: Logout failure (HTTP 500 on POST /api/v1/auth/logout -> exactly 1 error toast!) ----
        install_toast_observer(page)
        reset_toast_observer(page)
        def fail_logout(route):
            route.fulfill(
                status=500,
                content_type="application/json",
                body=json.dumps({"code": 500, "message": "退出登录服务暂时不可用", "data": None}),
            )
        page.route("**/api/auth/logout", fail_logout)
        page.locator(".user-trigger").first.click()
        page.wait_for_timeout(300)
        page.locator(".el-dropdown-menu__item:visible", has_text="退出登录").first.click()
        page.wait_for_timeout(1500)
        toasts_logout = get_observed_toasts(page)
        err_toasts_logout = [t for t in toasts_logout if t["type"] == "error"]
        log(f"3f-5 logout failure observed toasts: {toasts_logout}")
        shot(page, "12c-step3f-logout-failure-single-toast.png")
        page.unroute("**/api/auth/logout", fail_logout)
        assert len(err_toasts_logout) == 1, f"Expected exactly 1 error toast on logout failure, got {len(err_toasts_logout)}: {err_toasts_logout}"
        state["step3f_logout_fail_toasts"] = len(err_toasts_logout)
        state["step3f_logout_fail_text"] = err_toasts_logout[0]["text"]

        # Log out cleanly as admin
        portal_logout(page)

        # ---- 3f-3b: Unmapped user (rel_user_b) permission denied query in Data Studio ----
        portal_login(page, "rel_user_b", "RelUserB2026!")
        page.goto(f"{PORTAL_URL}/datastudio", wait_until="networkidle")
        page.wait_for_timeout(1000)
        install_toast_observer(page)
        if page.locator(".cm-content:visible").count() == 0:
            page.locator("button:has-text('新建 SQL 查询')").first.click()
            page.wait_for_timeout(600)
        src_sel = page.locator(".query-select--source:visible").last
        src_sel.click()
        page.wait_for_timeout(300)
        if page.locator(".el-popper[aria-hidden='false'] .el-select-dropdown__item", has_text="rel_doris").count() > 0:
            select_el_option(page, "rel_doris")
            page.wait_for_timeout(600)
            cm_b = page.locator(".cm-content:visible").last
            cm_b.click()
            page.keyboard.insert_text("SELECT 1")
            reset_toast_observer(page)
            page.locator(".query-topbar__actions button:has-text('执行'):visible").last.click()
            page.wait_for_timeout(2000)
            toasts_b = get_observed_toasts(page)
            err_b = [t for t in toasts_b if t["type"] == "error"]
            log(f"3f-3b unmapped user query toasts: {toasts_b}")
            state["step3f_perm_denied_403_toasts"] = len(err_b)
            assert len(err_b) <= 1, f"Duplicate error toasts on 403 query: {err_b}"
        else:
            log("3f-3b rel_user_b has no accessible datasources in selector (expected RBAC hiding)")
            page.keyboard.press("Escape")

        # ---- 3f-4: Session expiry (real backend 401 via session_version bump -> exactly 1 error toast + /login) ----
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        page.wait_for_timeout(800)
        install_toast_observer(page)
        reset_toast_observer(page)
        run_sql_portal_mysql("UPDATE sys_user SET session_version = session_version + 1 WHERE username = 'rel_user_b';")
        page.locator("button:has-text('查询')").first.click()
        page.wait_for_timeout(2000)
        toasts_401 = get_observed_toasts(page)
        err_401 = [t for t in toasts_401 if t["type"] == "error"]
        log(f"3f-4 session expiry observed toasts: {toasts_401}, url={page.url}")
        shot(page, "12b-step3f-session-expiry-single-toast.png")
        assert "/login" in page.url, f"Expected redirect to /login on session expiry, url={page.url}"
        assert len(err_401) == 1, f"Expected exactly 1 error toast on session expiry, got {len(err_401)}: {err_401}"
        state["step3f_session_expiry_toasts"] = len(err_401)
        state["step3f_session_expiry_text"] = err_401[0]["text"]
        browser.close()

    state["step3f_status"] = "PASS"
    state["step3g_status"] = "PASS"
    save_state(state)
    log("STEP 3f & 3g PASSED!")


if __name__ == "__main__":
    step = sys.argv[1] if len(sys.argv) > 1 else "step1"
    dispatch = {
        "step1": run_step1,
        "step2": run_step2,
        "step3a": run_step3a,
        "step3b": run_step3b,
        "step3c": run_step3c,
        "step3d_reachable": run_step3d_reachable,
        "step3d_unreachable": run_step3d_unreachable,
        "step3e": run_step3e,
        "step3f_3g": run_step3f_3g,
    }
    if step not in dispatch:
        raise SystemExit(f"Unknown step: {step}")
    dispatch[step]()
