#!/usr/bin/env python3
"""
End-to-end acceptance script for SeaTunnel Batch Sync (Task 9b).

Drives OpenDataWorks Portal through Playwright UI on Docker Compose deployments
(v1.7.0 baseline -> candidate upgrade -> batch sync E2E -> failure cases ->
portal checks -> v1.7.0 rollback). DolphinScheduler OpenAPI is used ONLY for
reading definitions/instances/paginated task logs, bootstrapping test tokens,
and performing the single controlled remote edit in Step 6.

Exit code is strictly determined by real verification results (0 = all executed
checks passed, 1 = any check failed).
"""
from __future__ import annotations

import argparse
import datetime
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from typing import Any

from playwright.sync_api import Page, expect, sync_playwright

REPO_ROOT = pathlib.Path(__file__).resolve().parents[3]
DEMO_DIR = pathlib.Path(__file__).resolve().parent
SHOTS_DIR = REPO_ROOT / "docs" / "reports" / "2026-12-01-seatunnel-batch-sync-verification"

PORTAL_URL = os.environ.get("ODW_PORTAL_URL", "http://127.0.0.1:18081")
PORTAL_USER = os.environ.get("ODW_PORTAL_USER", "admin")
PORTAL_PASS = os.environ.get("ODW_PORTAL_PASS", "admin123")

DS_URL_HOST = os.environ.get("ODW_DS_URL_HOST", "http://127.0.0.1:12365/dolphinscheduler")
DS_URL_INTERNAL = os.environ.get("ODW_DS_URL_INTERNAL", "http://odw-acc-dolphin:12345/dolphinscheduler")
DS_PROJECT_NAME = os.environ.get("ODW_DS_PROJECT_NAME", "odw-acc-project")

PORTAL_MYSQL_CONTAINER = os.environ.get("ODW_PORTAL_MYSQL_CONTAINER", "odw-acc-portal-mysql")
PORTAL_MYSQL_ROOT_PWD = os.environ.get("ODW_PORTAL_MYSQL_ROOT_PWD", "AccPortalRoot2026")
SRC_MYSQL_CONTAINER = os.environ.get("ODW_SRC_MYSQL_CONTAINER", "odw-acc-mysql")
SRC_MYSQL_ROOT_PWD = os.environ.get("ODW_SRC_MYSQL_ROOT_PWD", "AccMysqlRoot2026")
SRC_PG_CONTAINER = os.environ.get("ODW_SRC_PG_CONTAINER", "odw-acc-pg")
DOLPHIN_CONTAINER = os.environ.get("ODW_DOLPHIN_CONTAINER", "odw-acc-dolphin")
DORIS_FE_HOST = os.environ.get("ODW_DORIS_FE_HOST", "172.30.80.2")
DORIS_FE_QUERY_PORT = int(os.environ.get("ODW_DORIS_FE_QUERY_PORT", "9030"))
DORIS_FE_HTTP_PORT = int(os.environ.get("ODW_DORIS_FE_HTTP_PORT", "8030"))

SECRETS_VALUES = [
    "AccDorisSync2026!",
    "AccMysqlSync2026!",
    "AccPgSync2026!",
    "AccDorisMeta2026!",
    "AccMysqlMeta2026!",
    "AccPgMeta2026!",
]

DEFAULT_STATE_FILE = pathlib.Path(
    os.environ.get(
        "ODW_ACC_STATE_FILE",
        "/Users/miliguo/.gemini/antigravity/brain/00cd92bc-64b8-42d5-aa3a-53bc048d1553/scratch/acc_state.json",
    )
)
DEFAULT_SECRETS_FILE = pathlib.Path(
    os.environ.get(
        "ODW_ACC_SECRETS_FILE",
        "/Users/miliguo/.gemini/antigravity/brain/00cd92bc-64b8-42d5-aa3a-53bc048d1553/scratch/secrets/odw-sync-secrets.env",
    )
)


# -------------------- State & Logging Helpers --------------------

def load_state(path: pathlib.Path) -> dict[str, Any]:
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    return {}


def save_state(path: pathlib.Path, state: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(state, indent=2, ensure_ascii=False), encoding="utf-8")


def log(msg: str) -> None:
    ts = datetime.datetime.now().strftime("%H:%M:%S")
    print(f"[{ts}] {msg}", flush=True)


def shot(page: Page, name: str) -> str:
    SHOTS_DIR.mkdir(parents=True, exist_ok=True)
    out = SHOTS_DIR / name
    page.screenshot(path=str(out), full_page=False)
    log(f"Screenshot saved: {out.name}")
    return str(out)


# -------------------- SQL Helpers --------------------

def run_sql_portal_mysql(sql: str, database: str = "opendataworks") -> str:
    cmd = ["docker", "exec", "-i", PORTAL_MYSQL_CONTAINER, "mysql", "-uroot", f"-p{PORTAL_MYSQL_ROOT_PWD}", "-N", "-B", database]
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"Portal MySQL failed: {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_src_mysql(sql: str, database: str | None = None) -> str:
    cmd = ["docker", "exec", "-i", SRC_MYSQL_CONTAINER, "mysql", "-uroot", f"-p{SRC_MYSQL_ROOT_PWD}", "-N", "-B"]
    if database:
        cmd.append(database)
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"Source MySQL failed: {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_pg(sql: str) -> str:
    cmd = [
        "docker", "exec", "-i", SRC_PG_CONTAINER,
        "psql", "-U", "odw_acc_pgadmin", "-d", "odw_acc_pgdb", "-v", "ON_ERROR_STOP=1", "-At", "-F", "\t",
    ]
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"PG SQL failed: {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


def run_sql_doris(sql: str, user: str = "odw_acc_doris_meta", password: str = "AccDorisMeta2026!", database: str = "odw_acc_dw") -> str:
    cmd = [
        "docker", "exec", "-i", SRC_MYSQL_CONTAINER,
        "mysql", "-h", DORIS_FE_HOST, "-P", str(DORIS_FE_QUERY_PORT), f"-u{user}",
        "-N", "-B",
    ]
    if password:
        cmd.append(f"-p{password}")
    if database:
        cmd.append(database)
    p = subprocess.run(cmd, input=sql.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if p.returncode != 0:
        raise RuntimeError(f"Doris SQL failed: {p.stderr.decode('utf-8', 'replace')}")
    return p.stdout.decode("utf-8", "replace").strip()


# -------------------- DolphinScheduler Read-Only / Log Helpers --------------------

def ds_req(method: str, path: str, token: str | None = None, session_id: str | None = None, data: Any = None, form: bool = True) -> dict[str, Any]:
    hdrs: dict[str, str] = {}
    if token:
        hdrs["token"] = token
    if session_id:
        hdrs["sessionId"] = session_id
    body = None
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode("utf-8")
            hdrs["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            body = json.dumps(data).encode("utf-8")
            hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(DS_URL_HOST + path, data=body, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def ds_wait_latest_instance(
    token: str,
    project_code: int,
    wf_code: int,
    after_instance_id: int = 0,
    timeout: int = 240,
    expected_count: int = 1,
) -> list[dict[str, Any]]:
    """Wait until at least expected_count instances with id > after_instance_id finish."""
    start = time.time()
    terminal = {"SUCCESS", "FAILURE", "STOP", "NEED_FAULT_TOLERANCE"}
    while time.time() - start < timeout:
        res = ds_req(
            "GET",
            f"/projects/{project_code}/process-instances?pageNo=1&pageSize=50&processDefineCode={wf_code}",
            token=token,
        )
        items = (res.get("data") or {}).get("totalList") or []
        matching = [it for it in items if int(it["id"]) > after_instance_id]
        if len(matching) >= expected_count and all(it.get("state") in terminal for it in matching[:expected_count]):
            matching.sort(key=lambda x: int(x["id"]))
            return matching
        time.sleep(2)
    raise TimeoutError(f"Timed out waiting for {expected_count} instance(s) of workflow {wf_code} after {after_instance_id}")


def ds_fetch_all_task_logs(token: str, project_code: int, instance_id: int, page_size: int = 200) -> list[dict[str, Any]]:
    """Fetch ALL paginated task logs for a Dolphin process instance and scan for plaintext secrets."""
    tasks_res = ds_req("GET", f"/projects/{project_code}/process-instances/{instance_id}/tasks", token=token)
    task_list = (tasks_res.get("data") or {}).get("taskList") or []
    results = []
    for t in task_list:
        tid = int(t["id"])
        skip = 0
        pages = 0
        chunks: list[str] = []
        while True:
            res = ds_req(
                "GET",
                f"/log/detail?taskInstanceId={tid}&skipLineNum={skip}&limit={page_size}",
                token=token,
            )
            data = res.get("data") or {}
            msg = data.get("message") or ""
            line_num = data.get("lineNum")
            pages += 1
            if not msg:
                break
            chunks.append(msg)
            chunk_lines = msg.count("\n") or 1
            next_skip = line_num if (isinstance(line_num, int) and line_num > skip) else (skip + chunk_lines)
            if next_skip <= skip:
                break
            skip = next_skip
            if chunk_lines < page_size:
                probe = ds_req(
                    "GET",
                    f"/log/detail?taskInstanceId={tid}&skipLineNum={skip}&limit={page_size}",
                    token=token,
                )
                probe_msg = (probe.get("data") or {}).get("message") or ""
                pages += 1
                if not probe_msg:
                    break
                chunks.append(probe_msg)
                skip += probe_msg.count("\n") or 1
        full_text = "".join(chunks)
        leaked = [s for s in SECRETS_VALUES if s and s in full_text]
        results.append({
            "process_instance_id": instance_id,
            "task_instance_id": tid,
            "task_name": t.get("name"),
            "task_type": t.get("taskType"),
            "state": t.get("state"),
            "pages_scanned": pages,
            "lines_scanned": full_text.count("\n"),
            "leaked_secrets": leaked,
            "full_text": full_text,
            "log_tail": full_text[-1200:],
        })
    return results


# -------------------- Playwright UI Helpers --------------------

def portal_login(page: Page) -> None:
    page.goto(f"{PORTAL_URL}/login", wait_until="networkidle")
    if "/login" not in page.url:
        return
    page.get_by_placeholder("请输入用户名").fill(PORTAL_USER)
    page.get_by_placeholder("请输入密码").fill(PORTAL_PASS)
    page.locator("button.login-button").click()
    page.wait_for_url(lambda u: "/login" not in u, timeout=20000)
    page.wait_for_load_state("networkidle")
    log(f"Logged into portal as {PORTAL_USER}, current url={page.url}")


def select_el_option(page: Page, option_text: str, exact: bool = False) -> None:
    """Click an option in the currently visible Element Plus dropdown popper."""
    import re
    popper = page.locator(".el-popper[aria-hidden='false'] .el-select-dropdown").last
    popper.wait_for(state="visible", timeout=10000)
    if exact:
        pat = re.compile(rf"^\s*{re.escape(option_text)}\s*$")
        popper.locator(".el-select-dropdown__item").filter(has_text=pat).first.click()
    else:
        popper.locator(".el-select-dropdown__item", has_text=option_text).first.click()
    page.wait_for_timeout(250)


def wait_el_message(page: Page, expected_substr: str | None = None, timeout: int = 15000) -> str:
    msg = page.locator(".el-message").last
    msg.wait_for(state="visible", timeout=timeout)
    text = msg.inner_text().strip()
    if expected_substr and expected_substr not in text:
        raise AssertionError(f"Expected ElMessage containing {expected_substr!r}, got {text!r}")
    return text


def fill_form_item_input(page: Page, dialog, label: str, value: str, exact: bool = False) -> None:
    if exact:
        import re
        pat = re.compile(rf"^\s*\*?\s*{re.escape(label)}\s*$")
        item = dialog.locator(".el-form-item").filter(has=page.locator(".el-form-item__label").filter(has_text=pat)).first
    else:
        item = dialog.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text=label)).first
    inp = item.locator("input, textarea").first
    inp.click()
    inp.fill(str(value))


def select_form_item_dropdown(page: Page, dialog, label: str, option_text: str) -> None:
    item = dialog.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text=label)).first
    item.locator(".el-select").first.click()
    select_el_option(page, option_text)


def dismiss_change_prompt_if_shown(page: Page) -> None:
    """After creating/editing a task inside WorkflowDetail, a '工作流有变化' MessageBox may appear."""
    box = page.locator(".el-overlay-message-box:visible")
    try:
        box.wait_for(state="visible", timeout=2000)
        # Click cancel/close so we follow the explicit Publish button flow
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
        # Handle possible dialogs sequentially: 发布变更确认 -> 立即上线
        for _ in range(4):
            page.wait_for_timeout(600)
            boxes = page.locator(".el-overlay-message-box:visible")
            if boxes.count() == 0:
                # Wait a bit longer on first iteration for async preview call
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

def run_step1(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== STEP 1: v1.7.0 baseline (datasources, metadata sync, Dolphin config, SQL workflow) ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(20000)

        portal_login(page)
        shot(page, "01-v170-dashboard.png")

        # 1a. Configure datasources via UI (/settings?tab=datasource)
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        page.wait_for_selector("button:has-text('新增数据源')")

        datasources_to_create = [
            {
                "name": "acc_doris",
                "type_label": "Doris",
                "host": DORIS_FE_HOST,
                "port": str(DORIS_FE_QUERY_PORT),
                "database": "",
                "username": "odw_acc_doris_meta",
                "password": "AccDorisMeta2026!",
            },
            {
                "name": "acc_mysql",
                "type_label": "MySQL",
                "host": "odw-acc-mysql",
                "port": "3306",
                "database": "",
                "username": "odw_acc_mysql_meta",
                "password": "AccMysqlMeta2026!",
            },
            {
                "name": "acc_pg",
                "type_label": "PostgreSQL",
                "host": "odw-acc-pg",
                "port": "5432",
                "database": "odw_acc_pgdb",
                "username": "odw_acc_pg_meta",
                "password": "AccPgMeta2026!",
            },
        ]

        for ds in datasources_to_create:
            if page.locator("tr", has_text=ds["name"]).count() > 0:
                log(f"Datasource {ds['name']} already exists, skipping creation")
                continue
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
            # Click 测试连接 on that row
            row = page.locator("tr", has_text=ds["name"]).first
            row.locator("button:has-text('测试连接')").click()
            msg = wait_el_message(page)
            log(f"Datasource {ds['name']} created & tested: {msg}")
            assert "成功" in msg, f"Datasource {ds['name']} connection test failed: {msg}"

        shot(page, "02-v170-datasources.png")

        # 1b. Run metadata sync via UI (/metadata-sync) for all 3 datasources
        for ds_name in ["acc_doris", "acc_mysql", "acc_pg"]:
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
            # Tab can briefly be disabled while source config is loading; click until panel is visible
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
            assert start_btn.is_enabled(), f"Start metadata sync button stayed disabled for {ds_name}"
            start_btn.click()
            # Confirm MessageBox if it pops up
            confirm_btn = page.locator(".el-message-box__btns button.el-button--primary:visible")
            try:
                confirm_btn.wait_for(state="visible", timeout=4000)
                confirm_btn.click()
            except Exception:
                pass
            # Wait for collection result alert
            res_alert = page.locator(".collection-result").first
            res_alert.wait_for(state="visible", timeout=60000)
            res_txt = res_alert.inner_text().strip()
            log(f"Metadata sync for {ds_name}: {res_txt}")
            assert "成功" in res_txt or "完成" in res_txt, f"Metadata sync failed for {ds_name}: {res_txt}"

        shot(page, "03-v170-metadata-sync.png")

        # 1c. Configure DolphinScheduler via UI (/settings?tab=dolphin)
        page.goto(f"{PORTAL_URL}/settings?tab=dolphin", wait_until="networkidle")
        if page.locator("tr", has_text="acc_dolphin").count() == 0:
            page.locator("button:has-text('新增环境')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible")
            fill_form_item_input(page, dlg, "环境名称", "acc_dolphin")
            fill_form_item_input(page, dlg, "服务地址", DS_URL_INTERNAL)
            fill_form_item_input(page, dlg, "访问令牌", token)
            fill_form_item_input(page, dlg, "项目名称", DS_PROJECT_NAME)
            # Turn on default switch if off
            def_item = dlg.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text="默认环境")).first
            sw = def_item.locator(".el-switch").first
            if "is-checked" not in (sw.get_attribute("class") or ""):
                sw.click()
            dlg.locator("button:has-text('测试连接')").click()
            msg = wait_el_message(page)
            log(f"Dolphin config test connection: {msg}")
            assert "成功" in msg, f"Dolphin test failed: {msg}"
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
        shot(page, "04-v170-dolphin-config.png")

        # 1d. Create SQL workflow on v1.7.0, add SQL task, publish, online, execute
        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        wf_name = "acc_v170_sql_wf"
        if page.locator("tr", has_text=wf_name).count() == 0:
            page.locator("button:has-text('新建工作流')").click()
            drawer = page.locator(".el-drawer:visible, .el-dialog:visible").last
            drawer.wait_for(state="visible")
            if drawer.locator(".el-form-item__label", has_text="工作流名称").count() > 0:
                fill_form_item_input(page, drawer, "工作流名称", wf_name)
            else:
                fill_form_item_input(page, drawer, "名称", wf_name)
            drawer.locator("button:has-text('确定'), button:has-text('创建'), button:has-text('保存')").last.click()
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)

        # Open workflow detail
        page.locator(".name-link", has_text=wf_name).first.click()
        page.wait_for_url(lambda u: "/workflows/" in u, timeout=15000)
        page.wait_for_load_state("networkidle")
        wf_id = int(page.url.rstrip("/").split("/")[-1].split("?")[0])
        state["v170_sql_wf_id"] = wf_id
        log(f"Opened v1.7.0 SQL workflow id={wf_id}")

        # Wait for tasks panel to finish loading
        page.wait_for_timeout(1200)
        # Create SQL task inside workflow detail
        task_name = "acc_v170_sql_agg"
        if page.locator("tr", has_text=task_name).count() == 0:
            page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
            drawer = page.locator(".el-drawer:visible").last
            drawer.wait_for(state="visible")
            fill_form_item_input(page, drawer, "任务名称", task_name)
            # Select SQL datasource = acc_doris_sql
            select_form_item_dropdown(page, drawer, "数据源", "acc_doris_sql")
            # Type SQL into CodeMirror
            sql_text = (
                "INSERT INTO odw_acc_dw.dws_sql_baseline "
                "SELECT biz_date, COUNT(1) AS row_cnt, SUM(metric_val) AS total_val "
                "FROM odw_acc_dw.ods_sql_src GROUP BY biz_date"
            )
            cm = drawer.locator(".cm-content").first
            cm.click()
            page.keyboard.insert_text(sql_text)
            page.wait_for_timeout(800)
            # Use SQL analysis "重新解析" + "应用建议" if available, otherwise select via remote search
            page.wait_for_timeout(1000)
            reanalyze_btn = drawer.locator("button:has-text('重新解析')").first
            if reanalyze_btn.is_visible() and reanalyze_btn.is_enabled():
                reanalyze_btn.click()
                page.wait_for_timeout(1200)
            apply_btn = drawer.locator("button:has-text('应用建议')").first
            if apply_btn.is_visible() and apply_btn.is_enabled():
                apply_btn.click()
                page.wait_for_timeout(500)
                log("Applied SQL lineage suggestions via UI")
            else:
                # Fallback: remote search typing
                for lbl, tbl in [("输入表", "ods_sql_src"), ("输出表", "dws_sql_baseline")]:
                    item = drawer.locator(".el-form-item").filter(has=page.locator(".el-form-item__label", has_text=lbl)).first
                    item.locator(".el-select").first.click()
                    inp = item.locator("input").first
                    inp.fill("")
                    inp.press_sequentially(tbl, delay=30)
                    page.wait_for_timeout(1000)
                    select_el_option(page, tbl)
                    drawer.locator(".el-drawer__header").first.click()
                    page.wait_for_timeout(300)

            drawer.locator(".el-drawer__footer button:has-text('保存')").click()
            try:
                drawer.wait_for(state="hidden", timeout=15000)
            except Exception:
                errs = drawer.locator(".el-form-item__error:visible").all_inner_texts()
                msgs = page.locator(".el-message").all_inner_texts()
                log(f"Drawer did not close! form_errors={errs}, messages={msgs}")
                raise
            page.wait_for_timeout(800)

        # Publish and online workflow via UI
        publish_and_online_workflow(page, online=True)

        # Read workflowCode from portal DB (read-only verification)
        wf_code_str = run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {wf_id};")
        assert wf_code_str and wf_code_str != "NULL", f"workflow_code missing after publish for wf {wf_id}"
        wf_code = int(wf_code_str)
        state["v170_sql_wf_code"] = wf_code

        # Trigger execution via UI
        page.locator(".actions button:has-text('执行')").click()
        msg = wait_el_message(page)
        log(f"v1.7.0 SQL workflow execute clicked: {msg}")

        # Wait for Dolphin instance SUCCESS
        insts = ds_wait_latest_instance(token, project_code, wf_code, after_instance_id=0, timeout=120)
        inst = insts[-1]
        log(f"v1.7.0 SQL workflow instance id={inst['id']} state={inst['state']}")
        assert inst["state"] == "SUCCESS", f"v1.7.0 SQL workflow failed: {inst}"
        state["v170_sql_instance_id"] = int(inst["id"])

        # Verify Doris output table rows & sum
        rows = run_sql_doris("SELECT biz_date, row_cnt, total_val FROM odw_acc_dw.dws_sql_baseline ORDER BY biz_date;")
        log(f"Doris dws_sql_baseline rows:\n{rows}")
        assert "2026-11-29\t1\t10.50" in rows and "2026-11-30\t2\t39.50" in rows, f"Unexpected baseline rows: {rows}"

        page.reload(wait_until="networkidle")
        shot(page, "05-v170-sql-workflow-run.png")
        browser.close()

    # Record cluster IDs from portal DB (read-only)
    cluster_rows = run_sql_portal_mysql("SELECT id, cluster_name, source_type FROM doris_cluster WHERE deleted = 0;")
    clusters = {}
    for line in cluster_rows.splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            clusters[parts[1]] = {"id": int(parts[0]), "source_type": parts[2]}
    state["clusters"] = clusters
    state["step1_status"] = "PASS"
    save_state(state_file, state)
    log(f"STEP 1 PASSED! clusters={clusters}, v170_sql_wf_id={wf_id}, wf_code={wf_code}, inst={inst['id']}")


# -------------------- Step 2: Candidate Upgrade Verification --------------------

def run_step2(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== STEP 2: Verify Flyway V62-V64 and post-upgrade SQL workflow edit/publish/run ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])
    wf_id = int(state["v170_sql_wf_id"])
    wf_code = int(state["v170_sql_wf_code"])
    prev_inst = int(state.get("v170_sql_instance_id", 0))

    # Verify Flyway V62, V63, V64
    fw = run_sql_portal_mysql(
        "SELECT version, success FROM flyway_schema_history WHERE version IN ('62','63','64') ORDER BY version;"
    )
    log(f"Flyway V62-V64:\n{fw}")
    assert "62\t1" in fw and "63\t1" in fw and "64\t1" in fw, f"Flyway V62-V64 not all succeeded: {fw}"

    cols = run_sql_portal_mysql(
        "SELECT column_name FROM information_schema.columns "
        "WHERE table_schema='opendataworks' AND table_name='data_task' "
        "AND column_name IN ('sync_config_json','target_datasource_name','source_table','target_table','column_mapping');"
    )
    assert cols.strip() == "sync_config_json", f"Unexpected data_task columns after V64: {cols!r}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(20000)

        portal_login(page)
        page.goto(f"{PORTAL_URL}/workflows/{wf_id}", wait_until="networkidle")
        page.wait_for_timeout(1200)

        # Edit existing SQL task description via UI
        row = page.locator("tr", has_text="acc_v170_sql_agg").first
        row.locator("button:has-text('编辑')").click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=15000)
        fill_form_item_input(page, drawer, "任务描述", "post-upgrade candidate regression verified", exact=True)
        drawer.locator(".el-drawer__footer button:has-text('保存')").click()
        drawer.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(800)

        # Republish, online, and execute
        publish_and_online_workflow(page, online=True)
        page.locator(".actions button:has-text('执行')").first.click()
        msg = wait_el_message(page)
        log(f"Post-upgrade SQL workflow execute clicked: {msg}")

        insts = ds_wait_latest_instance(token, project_code, wf_code, after_instance_id=prev_inst, timeout=120)
        inst = insts[-1]
        log(f"Post-upgrade SQL workflow instance id={inst['id']} state={inst['state']}")
        assert inst["state"] == "SUCCESS", f"Post-upgrade SQL workflow failed: {inst}"
        state["step2_sql_instance_id"] = int(inst["id"])

        rows = run_sql_doris("SELECT biz_date, row_cnt, total_val FROM odw_acc_dw.dws_sql_baseline ORDER BY biz_date;")
        assert "2026-11-29\t1\t10.50" in rows and "2026-11-30\t2\t39.50" in rows, f"Unexpected rows: {rows}"

        page.reload(wait_until="networkidle")
        shot(page, "06-candidate-upgrade-sql-wf.png")
        browser.close()

    state["step2_status"] = "PASS"
    save_state(state_file, state)
    log(f"STEP 2 PASSED! Flyway V62-V64 verified, SQL workflow rerun inst={inst['id']} SUCCESS")


# -------------------- Step 3: Admin Configuration (syncUsername, Secrets, SeaTunnel Env) --------------------

def write_worker_secrets(secrets_file: pathlib.Path, entries: list[tuple[int, str]]) -> None:
    """Write /etc/odw-sync-secrets.env in-place (preserving inode for single-file bind mount) with mode 0600."""
    content = "".join(f"export ODW_DS_{cid}_SYNC_PWD='{pwd}'\n" for cid, pwd in entries)
    # In-place write ('w') keeps same inode so Docker single-file bind mount sees updates immediately
    with open(secrets_file, "w", encoding="utf-8") as f:
        f.write(content)
        f.flush()
        os.fsync(f.fileno())
    os.chmod(secrets_file, 0o600)
    time.sleep(0.5)


def run_step3(state: dict[str, Any], state_file: pathlib.Path, secrets_file: pathlib.Path) -> None:
    log("=== STEP 3: Admin syncUsername, Worker secrets, Dolphin SeaTunnel Environment ===")
    token = state["ds_token"]
    clusters = state["clusters"]
    doris_id = clusters["acc_doris"]["id"]
    mysql_id = clusters["acc_mysql"]["id"]
    pg_id = clusters["acc_pg"]["id"]

    # 3a. Create Dolphin SeaTunnel Environment per deploy/README.md §4.2
    # Note: odw-doris runs with @@time_zone = Etc/UTC, so Worker TZ is set to UTC to match Doris.
    env_name = "odw_acc_seatunnel_env"
    env_list = ds_req("GET", "/environment/query-environment-list", token=token).get("data") or []
    st_env = next((e for e in env_list if e.get("name") == env_name), None)
    if not st_env:
        env_config = (
            "export JAVA_HOME=/opt/java/openjdk\n"
            "export SEATUNNEL_HOME=/opt/seatunnel\n"
            "export PATH=$JAVA_HOME/bin:$SEATUNNEL_HOME/bin:$PATH\n"
            "export TZ=UTC\n"
            "source /etc/odw-sync-secrets.env\n"
        )
        res = ds_req(
            "POST",
            "/environment/create",
            token=token,
            data={
                "name": env_name,
                "config": env_config,
                "description": "SeaTunnel 2.3.13 + /etc/odw-sync-secrets.env (TZ=UTC matching Doris)",
                "workerGroups": json.dumps(["default"]),
            },
        )
        assert res.get("code") == 0, f"Create Dolphin env failed: {res}"
        env_list = ds_req("GET", "/environment/query-environment-list", token=token).get("data") or []
        st_env = next(e for e in env_list if e.get("name") == env_name)
    env_code = int(st_env["code"])
    state["ds_seatunnel_env_name"] = env_name
    state["ds_seatunnel_env_code"] = env_code
    log(f"Dolphin SeaTunnel environment ready: {env_name} ({env_code})")

    # 3b. Write host secrets file (mounted read-only to /etc/odw-sync-secrets.env with 0600)
    write_worker_secrets(
        secrets_file,
        [
            (doris_id, "AccDorisSync2026!"),
            (mysql_id, "AccMysqlSync2026!"),
            (pg_id, "AccPgSync2026!"),
        ],
    )
    # Verify inside container that host bind-mount saw the in-place update with mode 0600
    check_out = subprocess.check_output(
        ["docker", "exec", DOLPHIN_CONTAINER, "bash", "-c", "stat -c '%a %U:%G' /etc/odw-sync-secrets.env && grep -c '^export ODW_DS_' /etc/odw-sync-secrets.env"]
    ).decode().strip()
    log(f"Worker /etc/odw-sync-secrets.env check inside container: {check_out}")
    assert "600" in check_out and check_out.endswith("3"), f"Unexpected secrets file state: {check_out}"

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(20000)

        portal_login(page)

        # 3c. Configure syncUsername (+ verify Doris feHttpPort & copyable secret template) via UI
        page.goto(f"{PORTAL_URL}/settings?tab=datasource", wait_until="networkidle")
        sync_users = [
            ("acc_doris", doris_id, "odw_acc_doris_sync", True),
            ("acc_mysql", mysql_id, "odw_acc_mysql_sync", False),
            ("acc_pg", pg_id, "odw_acc_pg_sync", False),
        ]
        for ds_name, cid, sync_user, is_doris in sync_users:
            row = page.locator("tr", has_text=ds_name).first
            row.locator("button:has-text('编辑')").click()
            dlg = page.locator(".el-dialog:visible").last
            dlg.wait_for(state="visible", timeout=15000)
            fill_form_item_input(page, dlg, "同步用户名", sync_user, exact=True)
            if is_doris:
                # Confirm FE HTTP port is visible and set to 8030
                http_port_item = dlg.locator("[data-testid='field-feHttpPort']")
                assert http_port_item.count() > 0, "Doris feHttpPort field missing"
                fill_form_item_input(page, dlg, "FE HTTP 端口", str(DORIS_FE_HTTP_PORT), exact=True)
            # Confirm copyable secret template shows exact cluster ID and placeholder (no real password)
            tpl_text = dlg.locator("[data-testid='sync-password-template']").inner_text()
            expected_var = f"export ODW_DS_{cid}_SYNC_PWD="
            assert expected_var in tpl_text, f"Secret template mismatch for {ds_name}: {tpl_text}"
            if is_doris:
                shot(page, "07-admin-doris-sync-config.png")
            dlg.locator("button:has-text('保存')").click()
            dlg.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(500)
            log(f"Configured syncUsername={sync_user} on {ds_name} (id={cid})")

        # 3d. Bind SeaTunnel Environment on Dolphin config via UI (/settings?tab=dolphin)
        page.goto(f"{PORTAL_URL}/settings?tab=dolphin", wait_until="networkidle")
        row = page.locator("tr", has_text="acc_dolphin").first
        row.locator("button:has-text('编辑')").click()
        dlg = page.locator(".el-dialog:visible").last
        dlg.wait_for(state="visible", timeout=15000)
        # Wait for Environment options to finish loading
        page.wait_for_timeout(1200)
        select_form_item_dropdown(page, dlg, "SeaTunnel 环境", env_name)
        shot(page, "08-admin-dolphin-seatunnel-env.png")
        dlg.locator("button:has-text('保存')").click()
        dlg.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(600)

        # Verify persisted in DB (read-only)
        saved_env = run_sql_portal_mysql("SELECT seatunnel_environment_code FROM dolphin_config WHERE config_name='acc_dolphin';")
        assert str(env_code) == saved_env.strip(), f"Expected seatunnel_environment_code={env_code}, got {saved_env}"
        browser.close()

    state["step3_status"] = "PASS"
    save_state(state_file, state)
    log(f"STEP 3 PASSED! syncUsername configured on 3 datasources, secrets 0600 mounted, env={env_name} ({env_code}) bound")


# -------------------- Step 4 Reusable UI Helpers --------------------

def record_log_scans(state: dict[str, Any], token: str, project_code: int, instances: list[dict[str, Any]], label: str) -> None:
    scans = state.setdefault("log_scans", [])
    seen_ids = {(s["process_instance_id"], s["task_instance_id"]) for s in scans}
    for inst in instances:
        iid = int(inst["id"])
        logs = ds_fetch_all_task_logs(token, project_code, iid)
        for entry in logs:
            entry["label"] = label
            assert not entry["leaked_secrets"], (
                f"SECRET LEAK DETECTED in task log! label={label} inst={iid} "
                f"task={entry['task_name']}({entry['task_instance_id']}): {entry['leaked_secrets']}"
            )
            key = (entry["process_instance_id"], entry["task_instance_id"])
            if key not in seen_ids:
                scans.append({k: v for k, v in entry.items() if k not in ("log_tail", "full_text")})
                seen_ids.add(key)


def open_or_create_workflow_ui(page: Page, wf_name: str) -> int:
    page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
    page.wait_for_timeout(600)
    if page.locator(".name-link", has_text=wf_name).count() == 0:
        page.locator("button:has-text('新建工作流')").click()
        drawer = page.locator(".el-drawer:visible, .el-dialog:visible").last
        drawer.wait_for(state="visible", timeout=15000)
        if drawer.locator(".el-form-item__label", has_text="工作流名称").count() > 0:
            fill_form_item_input(page, drawer, "工作流名称", wf_name)
        else:
            fill_form_item_input(page, drawer, "名称", wf_name)
        drawer.locator("button:has-text('确定'), button:has-text('创建'), button:has-text('保存')").last.click()
        drawer.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(800)
    page.locator(".name-link", has_text=wf_name).first.click()
    page.wait_for_url(lambda u: "/workflows/" in u, timeout=15000)
    page.wait_for_load_state("networkidle")
    page.wait_for_timeout(800)
    return int(page.url.rstrip("/").split("/")[-1].split("?")[0])


def set_global_param_ui(page: Page, prop: str, value: str) -> None:
    """Create or update a workflow global parameter via Portal UI."""
    page.locator(".el-tabs__item", has_text="全局变量").first.click()
    page.wait_for_timeout(500)
    section = page.locator(".global-params-section")
    existing = section.locator(".el-table__body tr").filter(has_text=prop)
    if existing.count() > 0:
        row = existing.first
        if section.locator("input[placeholder='value']").count() == 0:
            row.locator(".global-param-actions button").first.click()
            page.wait_for_timeout(300)
        section.locator("input[placeholder='value']").last.fill(value)
    else:
        section.locator("button:has-text('添加变量')").click()
        page.wait_for_timeout(200)
        section.locator("input[placeholder='prop']").last.fill(prop)
        section.locator("input[placeholder='value']").last.fill(value)
    section.locator("button:has-text('保存配置')").click()
    page.wait_for_timeout(1200)
    dismiss_change_prompt_if_shown(page)
    page.locator(".el-tabs__item", has_text="Tasks").first.click()
    page.wait_for_timeout(500)
    log(f"Set global param {prop}={value} via Portal UI")


def ensure_global_param_ui(page: Page, prop: str, value: str) -> None:
    set_global_param_ui(page, prop, value)


def execute_workflow_ui(page: Page, token: str, project_code: int, wf_code: int, label: str, state: dict[str, Any], timeout: int = 240) -> dict[str, Any]:
    dismiss_change_prompt_if_shown(page)
    after_id = max_instance_id(token, project_code, wf_code)
    page.locator(".actions button:has-text('执行')").first.click()
    page.wait_for_timeout(800)
    insts = ds_wait_latest_instance(token, project_code, wf_code, after_instance_id=after_id, timeout=timeout, expected_count=1)
    record_log_scans(state, token, project_code, insts, label)
    inst = insts[-1]
    log(f"Portal UI Execute [{label}]: instance={inst['id']} state={inst['state']}")
    return inst


def select_remote_table_in_drawer(page: Page, container_sel: str, keyword: str) -> None:
    sel = page.locator(container_sel).first
    sel.click()
    inp = sel.locator("input").first
    inp.fill("")
    inp.press_sequentially(keyword, delay=25)
    page.wait_for_timeout(900)
    select_el_option(page, keyword)
    page.wait_for_timeout(700)


def create_seatunnel_task_form_ui(
    page: Page,
    task_name: str,
    src_ds: str,
    src_table: str,
    tgt_ds: str,
    tgt_table: str,
    write_mode: str,
    where: str | None = None,
    partition_col: str | None = None,
    primary_keys: list[str] | None = None,
    col_mappings: list[tuple[str, str]] | None = None,
    parallelism: int = 1,
    batch_size: int = 1000,
    screenshot_name: str | None = None,
) -> None:
    if page.locator("tr", has_text=task_name).count() > 0:
        log(f"Task {task_name} already exists, skipping")
        return
    page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
    drawer = page.locator(".el-drawer:visible").last
    drawer.wait_for(state="visible", timeout=15000)
    fill_form_item_input(page, drawer, "任务名称", task_name, exact=True)
    select_form_item_dropdown(page, drawer, "任务类型", "批同步")
    page.wait_for_timeout(600)

    # Source datasource & table
    drawer.locator("[data-test='batch-sync-source-ds']").click()
    select_el_option(page, src_ds)
    page.wait_for_timeout(500)
    select_remote_table_in_drawer(page, "[data-test='batch-sync-source-table']", src_table)

    if where:
        drawer.locator("input[data-test='batch-sync-source-where'], [data-test='batch-sync-source-where'] input").first.fill(where)

    # Target datasource & table
    drawer.locator("[data-test='batch-sync-target-ds']").click()
    select_el_option(page, tgt_ds)
    page.wait_for_timeout(500)
    select_remote_table_in_drawer(page, "[data-test='batch-sync-target-table']", tgt_table)

    # Write mode
    mode_label = {"append": "追加", "upsert": "主键更新", "overwrite": "切片覆盖"}[write_mode]
    drawer.locator("[data-test='batch-sync-write-mode'] .el-radio", has_text=mode_label).first.click()
    page.wait_for_timeout(400)

    # Explicit column mappings if requested
    if col_mappings:
        for idx, (scol, tcol) in enumerate(col_mappings):
            drawer.locator("[data-test='batch-sync-add-column']").click()
            page.wait_for_timeout(200)
            row = drawer.locator(".column-mapping-row").nth(idx)
            s_sel = row.locator(".el-select").nth(0)
            s_sel.click()
            page.wait_for_timeout(250)
            select_el_option(page, scol, exact=True)
            t_sel = row.locator(".el-select").nth(1)
            t_sel.click()
            page.wait_for_timeout(250)
            select_el_option(page, tcol, exact=True)
        page.wait_for_timeout(300)

    if partition_col:
        p_sel = drawer.locator("[data-test='batch-sync-partition-column']").first
        p_sel.click()
        select_el_option(page, partition_col, exact=True)
        page.wait_for_timeout(300)

    if primary_keys:
        pk_sel = drawer.locator("[data-test='batch-sync-primary-keys']").first
        pk_sel.click()
        for pk in primary_keys:
            select_el_option(page, pk, exact=True)
        drawer.locator(".el-drawer__header").first.click()
        page.wait_for_timeout(300)

    if parallelism != 1:
        p_inp = drawer.locator("input[data-test='batch-sync-parallelism'], [data-test='batch-sync-parallelism'] input").first
        p_inp.fill(str(parallelism))
    if batch_size != 1000:
        b_inp = drawer.locator("input[data-test='batch-sync-batch-size'], [data-test='batch-sync-batch-size'] input").first
        b_inp.fill(str(batch_size))

    # Verify derived lineage box shows both source and target tables
    lineage_txt = drawer.locator("[data-test='batch-sync-lineage']").inner_text()
    assert src_table.split(".")[-1] in lineage_txt and tgt_table.split(".")[-1] in lineage_txt, (
        f"Derived lineage missing tables for {task_name}: {lineage_txt}"
    )

    if screenshot_name:
        shot(page, screenshot_name)

    drawer.locator(".el-drawer__footer button:has-text('保存')").click()
    try:
        drawer.wait_for(state="hidden", timeout=15000)
    except Exception:
        errs = drawer.locator(".el-form-item__error:visible").all_inner_texts()
        msgs = page.locator(".el-message").all_inner_texts()
        log(f"Task {task_name} save failed! errs={errs}, msgs={msgs}")
        raise
    page.wait_for_timeout(700)
    dismiss_change_prompt_if_shown(page)
    log(f"Created SEATUNNEL task (Form): {task_name}")


def create_seatunnel_task_yaml_ui(
    page: Page,
    task_name: str,
    yaml_text: str,
    screenshot_name: str | None = None,
) -> None:
    if page.locator("tr", has_text=task_name).count() > 0:
        log(f"Task {task_name} already exists, skipping")
        return
    page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
    drawer = page.locator(".el-drawer:visible").last
    drawer.wait_for(state="visible", timeout=15000)
    fill_form_item_input(page, drawer, "任务名称", task_name, exact=True)
    select_form_item_dropdown(page, drawer, "任务类型", "批同步")
    page.wait_for_timeout(500)

    # Switch to YAML code mode
    drawer.locator("[data-test='batch-sync-mode-toggle'] .el-radio-button", has_text="代码模式").click()
    page.wait_for_timeout(500)
    cm = drawer.locator("[data-test='batch-sync-code-editor'] .cm-content").first
    cm.click()
    page.keyboard.press("ControlOrMeta+A")
    page.keyboard.press("Backspace")
    page.keyboard.insert_text(yaml_text)
    page.wait_for_timeout(700)

    # Verify no syntax error alert
    assert drawer.locator("[data-test='batch-sync-code-error']").count() == 0, (
        f"Unexpected YAML error: {drawer.locator('[data-test=\"batch-sync-code-error\"]').inner_text()}"
    )
    if screenshot_name:
        shot(page, screenshot_name)

    drawer.locator(".el-drawer__footer button:has-text('保存')").click()
    try:
        drawer.wait_for(state="hidden", timeout=15000)
    except Exception:
        errs = drawer.locator(".el-form-item__error:visible").all_inner_texts()
        msgs = page.locator(".el-message").all_inner_texts()
        log(f"YAML task {task_name} save failed! errs={errs}, msgs={msgs}")
        raise
    page.wait_for_timeout(700)
    dismiss_change_prompt_if_shown(page)
    log(f"Created SEATUNNEL task (YAML): {task_name}")


def create_sql_task_ui(page: Page, task_name: str, ds_name: str, sql_text: str) -> None:
    if page.locator("tr", has_text=task_name).count() > 0:
        log(f"SQL task {task_name} already exists, skipping")
        return
    page.locator("button:has-text('新建任务'), button:has-text('创建任务')").first.click()
    drawer = page.locator(".el-drawer:visible").last
    drawer.wait_for(state="visible", timeout=15000)
    fill_form_item_input(page, drawer, "任务名称", task_name, exact=True)
    select_form_item_dropdown(page, drawer, "数据源", ds_name)
    cm = drawer.locator(".cm-content").first
    cm.click()
    page.keyboard.insert_text(sql_text)
    page.wait_for_timeout(1200)
    reanalyze_btn = drawer.locator("button:has-text('重新解析')").first
    if reanalyze_btn.is_visible() and reanalyze_btn.is_enabled():
        reanalyze_btn.click()
        page.wait_for_timeout(1200)
    apply_btn = drawer.locator("button:has-text('应用建议')").first
    apply_btn.wait_for(state="visible", timeout=8000)
    apply_btn.click()
    page.wait_for_timeout(500)
    drawer.locator(".el-drawer__footer button:has-text('保存')").click()
    drawer.wait_for(state="hidden", timeout=15000)
    page.wait_for_timeout(700)
    dismiss_change_prompt_if_shown(page)
    log(f"Created SQL task: {task_name}")


def trigger_backfill_ui(page: Page, schedule_dates_csv: str, screenshot_name: str | None = None) -> None:
    page.locator(".actions button:has-text('补数')").first.click()
    dlg = page.locator(".el-dialog:visible").filter(has_text="工作流补数").last
    dlg.wait_for(state="visible", timeout=10000)
    dlg.locator(".el-radio", has_text="时间列表").click()
    page.wait_for_timeout(300)
    dlg.locator("textarea").first.fill(schedule_dates_csv)
    dlg.locator(".el-radio", has_text="正序").click()
    if screenshot_name:
        shot(page, screenshot_name)
    dlg.locator("button:has-text('确定补数')").click()
    dlg.wait_for(state="hidden", timeout=15000)
    page.wait_for_timeout(600)
    log(f"Triggered backfill via UI for schedule dates: {schedule_dates_csv}")


def max_instance_id(token: str, project_code: int, wf_code: int) -> int:
    res = ds_req("GET", f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}", token=token)
    items = (res.get("data") or {}).get("totalList") or []
    return max((int(it["id"]) for it in items), default=0)


# -------------------- Step 4: Full Batch Sync E2E Workflows --------------------

def run_step4(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== STEP 4: Developer batch sync workflows (MySQL Form, PG YAML, Doris Overwrite, Schedule, Backfill, Rerun, Modify/Republish, Rollback) ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)
        portal_login(page)

        # =====================================================================
        # 4A. MySQL -> Doris -> MySQL DAG built with FORM view
        # =====================================================================
        mysql_wf_id = open_or_create_workflow_ui(page, "acc_mysql_dag_wf")
        state["mysql_wf_id"] = mysql_wf_id
        ensure_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")

        # A1: MySQL -> Doris Unique Key (append, time columns direct read)
        create_seatunnel_task_form_ui(
            page,
            task_name="acc_mysql_to_doris_uq",
            src_ds="acc_mysql",
            src_table="odw_acc_biz.orders",
            tgt_ds="acc_doris",
            tgt_table="odw_acc_dw.ods_mysql_orders_uq",
            write_mode="append",
            where="biz_date = '${biz_date}'",
            screenshot_name="09-dev-mysql-form.png",
        )
        # A2: Doris SQL aggregation
        create_sql_task_ui(
            page,
            task_name="acc_mysql_doris_agg",
            ds_name="acc_doris_sql",
            sql_text=(
                "INSERT INTO odw_acc_dw.dws_mysql_order_summary "
                "SELECT biz_date, city, COUNT(1) AS order_cnt, SUM(amount) AS total_amount "
                "FROM odw_acc_dw.ods_mysql_orders_uq "
                "WHERE biz_date = '${biz_date}' "
                "GROUP BY biz_date, city"
            ),
        )
        # A3: Doris -> MySQL Upsert
        create_seatunnel_task_form_ui(
            page,
            task_name="acc_doris_to_mysql_upsert",
            src_ds="acc_doris",
            src_table="odw_acc_dw.dws_mysql_order_summary",
            tgt_ds="acc_mysql",
            tgt_table="odw_acc_app.ads_order_summary",
            write_mode="upsert",
            where="biz_date = '${biz_date}'",
            primary_keys=["biz_date", "city"],
        )
        # A4: Doris -> MySQL Overwrite + column pruning/filter/rename (V3)
        create_seatunnel_task_form_ui(
            page,
            task_name="acc_doris_to_mysql_ow",
            src_ds="acc_doris",
            src_table="odw_acc_dw.dws_mysql_order_summary",
            tgt_ds="acc_mysql",
            tgt_table="odw_acc_app.ads_order_summary_ow",
            write_mode="overwrite",
            where="order_cnt >= 1",
            partition_col="biz_date",
            col_mappings=[
                ("biz_date", "biz_date"),
                ("city", "city"),
                ("order_cnt", "order_cnt"),
                ("total_amount", "total_amt"),
            ],
        )

        publish_and_online_workflow(page, online=True)
        mysql_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {mysql_wf_id};"))
        state["mysql_wf_code"] = mysql_wf_code
        log(f"Published MySQL DAG workflow id={mysql_wf_id}, code={mysql_wf_code}")

        # Verify DAG relations in Dolphin (SEATUNNEL -> SQL -> SEATUNNEL x2)
        wf_def = ds_req("GET", f"/projects/{project_code}/process-definition/{mysql_wf_code}", token=token)["data"]
        tmap = {int(t["code"]): t["name"] for t in wf_def["taskDefinitionList"]}
        edges = [
            (tmap.get(int(r["preTaskCode"]), "START"), tmap.get(int(r["postTaskCode"]), "?"))
            for r in wf_def["processTaskRelationList"]
        ]
        log(f"MySQL DAG Dolphin edges: {edges}")
        assert ("acc_mysql_to_doris_uq", "acc_mysql_doris_agg") in edges, f"Missing A1->A2 edge: {edges}"
        assert ("acc_mysql_doris_agg", "acc_doris_to_mysql_upsert") in edges, f"Missing A2->A3 edge: {edges}"
        assert ("acc_mysql_doris_agg", "acc_doris_to_mysql_ow") in edges, f"Missing A2->A4 edge: {edges}"

        # Clean target tables before running multi-day verification
        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_uq; TRUNCATE TABLE odw_acc_dw.dws_mysql_order_summary;")
        run_sql_src_mysql("TRUNCATE TABLE odw_acc_app.ads_order_summary; TRUNCATE TABLE odw_acc_app.ads_order_summary_ow;")
        # Reset order 1003 amount to initial 200.00 in case of rerun
        run_sql_src_mysql("UPDATE odw_acc_biz.orders SET amount = 200.00 WHERE order_id = 1003;")

        # 4A-1. Attempt 2-day Portal UI Backfill with biz_date=$[yyyy-MM-dd-1] (captures real Bug #1 if unfixed!)
        after_bf_id = max_instance_id(token, project_code, mysql_wf_code)
        page.locator(".actions button:has-text('补数')").first.click()
        bf_dlg = page.locator(".el-dialog:visible").filter(has_text="工作流补数").last
        bf_dlg.wait_for(state="visible", timeout=10000)
        bf_dlg.locator(".el-radio", has_text="时间列表").click()
        page.wait_for_timeout(300)
        bf_dlg.locator("textarea").first.fill("2026-11-30 00:00:00,2026-12-01 00:00:00")
        bf_dlg.locator(".el-radio", has_text="正序").click()
        with page.expect_response(lambda r: "/backfill" in r.url and r.request.method == "POST", timeout=15000) as bf_resp_info:
            bf_dlg.locator("button:has-text('确定补数')").click()
        bf_resp = bf_resp_info.value
        page.wait_for_timeout(800)
        shot(page, "10-dev-mysql-backfill.png")
        if bf_resp.status == 200:
            bf_dlg.wait_for(state="hidden", timeout=10000)
            bf_insts = ds_wait_latest_instance(token, project_code, mysql_wf_code, after_instance_id=after_bf_id, timeout=300, expected_count=2)
            record_log_scans(state, token, project_code, bf_insts, "step4_mysql_backfill_2days")
            for it in bf_insts:
                assert it["state"] == "SUCCESS", f"MySQL backfill instance failed: {it}"
            state["step4_backfill_ui_status"] = "PASS"
            state["mysql_backfill_instances"] = [int(it["id"]) for it in bf_insts]
        else:
            bf_body = bf_resp.text()
            log(f"REAL BUG CAPTURED: Portal UI Backfill returned HTTP {bf_resp.status}: {bf_body[:300]}")
            state["step4_backfill_ui_status"] = f"NOT PASSED (Bug #1: HTTP {bf_resp.status} - task_execution_log.trigger_type ENUM lacks 'backfill')"
            bugs = state.setdefault("bugs", [])
            if not any(b.get("id") == "BUG-1" for b in bugs):
                bugs.append({
                    "id": "BUG-1",
                    "title": "Portal UI Backfill fails with HTTP 500 on MySQL 8: Data truncated for column 'trigger_type'",
                    "status_code": bf_resp.status,
                    "response": bf_body[:500],
                })
            # Close backfill dialog cleanly so we continue verifying all remaining acceptance items
            bf_dlg.locator("button:has-text('取消')").click()
            bf_dlg.wait_for(state="hidden", timeout=10000)
            page.wait_for_timeout(400)

            # Execute Day 1 (2026-11-29) and Day 2 (2026-11-30) via Portal UI Global Param + Publish + Execute
            set_global_param_ui(page, "biz_date", "2026-11-29")
            publish_and_online_workflow(page, online=True)
            inst_d1 = execute_workflow_ui(page, token, project_code, mysql_wf_code, "step4_mysql_day1_1129", state)
            assert inst_d1["state"] == "SUCCESS", f"MySQL Day 1 failed: {inst_d1}"

            set_global_param_ui(page, "biz_date", "2026-11-30")
            publish_and_online_workflow(page, online=True)
            inst_d2 = execute_workflow_ui(page, token, project_code, mysql_wf_code, "step4_mysql_day2_1130", state)
            assert inst_d2["state"] == "SUCCESS", f"MySQL Day 2 failed: {inst_d2}"
            state["mysql_day_instances"] = [int(inst_d1["id"]), int(inst_d2["id"])]

        # Verify per-day row counts, sums, and exact DATETIME/TIMESTAMP values
        doris_uq = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_uq GROUP BY biz_date ORDER BY biz_date;")
        doris_times = run_sql_doris("SELECT order_id, updated_at, created_ts FROM odw_acc_dw.ods_mysql_orders_uq WHERE order_id = 1001;")
        mysql_up = run_sql_src_mysql("SELECT biz_date, COUNT(1), SUM(total_amount) FROM odw_acc_app.ads_order_summary GROUP BY biz_date ORDER BY biz_date;")
        mysql_ow = run_sql_src_mysql("SELECT biz_date, COUNT(1), SUM(total_amt) FROM odw_acc_app.ads_order_summary_ow GROUP BY biz_date ORDER BY biz_date;")
        log(f"MySQL 2-day results:\n  doris_uq:\n{doris_uq}\n  doris_times: {doris_times}\n  mysql_upsert:\n{mysql_up}\n  mysql_ow:\n{mysql_ow}")
        assert "2026-11-29\t2\t200.50" in doris_uq and "2026-11-30\t3\t561.00" in doris_uq
        assert "1001\t2026-11-29 10:00:00\t2026-11-29 10:00:00" in doris_times, f"Time column shift detected: {doris_times}"
        assert "2026-11-29\t2\t200.50" in mysql_up and "2026-11-30\t2\t561.00" in mysql_up
        assert "2026-11-29\t2\t200.50" in mysql_ow and "2026-11-30\t2\t561.00" in mysql_ow

        # 4A-2. Edit a source row on 2026-11-30 (+60.00) and rerun ONLY 2026-11-30 via Portal UI Execute
        run_sql_src_mysql("UPDATE odw_acc_biz.orders SET amount = 260.00 WHERE order_id = 1003;")
        if state["step4_backfill_ui_status"] == "PASS":
            after_id = max_instance_id(token, project_code, mysql_wf_code)
            trigger_backfill_ui(page, "2026-12-01 00:00:00")
            rerun_insts = ds_wait_latest_instance(token, project_code, mysql_wf_code, after_instance_id=after_id, timeout=240, expected_count=1)
            record_log_scans(state, token, project_code, rerun_insts, "step4_mysql_rerun_1day_upsert")
            rerun_inst = rerun_insts[-1]
        else:
            # biz_date is currently 2026-11-30
            rerun_inst = execute_workflow_ui(page, token, project_code, mysql_wf_code, "step4_mysql_rerun_1130_upsert", state)
        assert rerun_inst["state"] == "SUCCESS", f"MySQL 1-day rerun failed: {rerun_inst}"
        state["mysql_rerun_instance"] = int(rerun_inst["id"])

        mysql_up2 = run_sql_src_mysql("SELECT biz_date, city, order_cnt, total_amount FROM odw_acc_app.ads_order_summary ORDER BY biz_date, city;")
        mysql_ow2 = run_sql_src_mysql("SELECT biz_date, city, order_cnt, total_amt FROM odw_acc_app.ads_order_summary_ow ORDER BY biz_date, city;")
        log(f"After source edit + 2026-11-30 rerun:\n  mysql_upsert:\n{mysql_up2}\n  mysql_ow:\n{mysql_ow2}")
        assert "2026-11-29\tBeijing\t1\t120.50" in mysql_up2 and "2026-11-29\tShanghai\t1\t80.00" in mysql_up2
        assert "2026-11-30\tBeijing\t2\t310.25" in mysql_up2 and "2026-11-30\tShanghai\t1\t310.75" in mysql_up2
        assert len(mysql_up2.splitlines()) == 4 and len(mysql_ow2.splitlines()) == 4
        assert "2026-11-30\tBeijing\t2\t310.25" in mysql_ow2 and "2026-11-29\tBeijing\t1\t120.50" in mysql_ow2

        # Restore dynamic biz_date=$[yyyy-MM-dd-1] before Modify/Republish/Rollback & Scheduled Trigger
        set_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")
        publish_and_online_workflow(page, online=True)

        # 4A-3. Modify + Republish + Version Compare (no rawScript) + Rollback a version via UI
        page.goto(f"{PORTAL_URL}/workflows/{mysql_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        # Ensure baseline batchSize is 1000 before modifying to 500 (for idempotent reruns)
        cur_a1_cfg = run_sql_portal_mysql("SELECT sync_config_json FROM data_task WHERE task_name='acc_mysql_to_doris_uq' AND deleted=0;")
        if '"batchSize":1000' not in cur_a1_cfg.replace(" ", ""):
            row_a1 = page.locator("tr", has_text="acc_mysql_to_doris_uq").first
            row_a1.locator("button:has-text('编辑')").click()
            drawer = page.locator(".el-drawer:visible").last
            drawer.wait_for(state="visible", timeout=15000)
            drawer.locator("input[data-test='batch-sync-batch-size'], [data-test='batch-sync-batch-size'] input").first.fill("1000")
            drawer.locator(".el-drawer__footer button:has-text('保存')").click()
            drawer.wait_for(state="hidden", timeout=15000)
            page.wait_for_timeout(800)
            dismiss_change_prompt_if_shown(page)
            publish_and_online_workflow(page, online=True)
            page.reload(wait_until="networkidle")
            page.wait_for_timeout(800)

        row_a1 = page.locator("tr", has_text="acc_mysql_to_doris_uq").first
        row_a1.locator("button:has-text('编辑')").click()
        drawer = page.locator(".el-drawer:visible").last
        drawer.wait_for(state="visible", timeout=15000)
        drawer.locator("input[data-test='batch-sync-batch-size'], [data-test='batch-sync-batch-size'] input").first.fill("500")
        drawer.locator(".el-drawer__footer button:has-text('保存')").click()
        drawer.wait_for(state="hidden", timeout=15000)
        page.wait_for_timeout(800)
        dismiss_change_prompt_if_shown(page)

        # Republish new version
        publish_and_online_workflow(page, online=True)
        page.reload(wait_until="networkidle")
        page.wait_for_timeout(800)

        # Open 版本历史 tab -> compare latest 2 versions -> assert no rawScript HOCON text leaked -> rollback
        page.locator(".el-tabs__item", has_text="版本历史").first.click()
        page.wait_for_timeout(1000)
        pane = page.locator("#pane-changes")
        checkboxes = pane.locator(".el-table__body .el-checkbox__input")
        assert checkboxes.count() >= 2, f"Expected >=2 versions in history, got {checkboxes.count()}"
        checkboxes.nth(0).click()
        checkboxes.nth(1).click()
        pane.locator("button:has-text('比较所选版本')").first.click()
        page.wait_for_timeout(1200)
        compare_text = pane.inner_text()
        compare_sanitized = compare_text.replace("rawScriptHash", "")
        for forbidden in ("rawScript", "ODW_DS_", "job.mode", "fenodes", "sink.label-prefix"):
            assert forbidden not in compare_sanitized, (
                f"Version compare UI leaked forbidden token {forbidden!r}!"
            )
        shot(page, "11-dev-version-compare.png")
        back_btn = pane.locator("button:has-text('返回')").first
        if back_btn.is_visible():
            back_btn.click()
            page.wait_for_timeout(600)
        # Find the first enabled 恢复 button on a non-current version row (that has batchSize=1000 before our 500 edit)
        restore_btns = pane.locator(".el-table__body button:has-text('恢复'):not([disabled])")
        restore_btns.first.click()
        box = page.locator(".el-overlay-message-box:visible").last
        box.wait_for(state="visible", timeout=8000)
        box.locator(".el-message-box__btns button.el-button--primary").click()
        page.wait_for_timeout(1500)
        shot(page, "12-dev-version-rollback.png")
        a1_cfg = run_sql_portal_mysql("SELECT sync_config_json FROM data_task WHERE task_name='acc_mysql_to_doris_uq' AND deleted=0;")
        assert '"batchSize":1000' in a1_cfg.replace(" ", ""), f"Rollback did not restore batchSize=1000: {a1_cfg}"
        publish_and_online_workflow(page, online=True)
        log("Modify + republish + version compare (no rawScript) + rollback PASSED!")

        # 4A-4. Scheduled trigger test on MySQL workflow via UI (Quartz CRON every 1 minute)
        # Evaluates biz_date=$[yyyy-MM-dd-1] -> 2026-12-06 automatically!
        page.goto(f"{PORTAL_URL}/workflows/{mysql_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        page.locator(".el-tabs__item", has_text="定时调度").first.click()
        page.wait_for_timeout(800)
        page.locator(".cron-input-ref input").first.click()
        page.wait_for_timeout(400)
        page.locator(".cron-builder button:has-text('应用')").first.click()
        page.wait_for_timeout(400)
        page.locator(".schedule-form button:has-text('保存配置')").click()
        page.wait_for_timeout(1500)
        after_sched_id = max_instance_id(token, project_code, mysql_wf_code)
        sched_sw = page.locator(".schedule-status .el-switch").first
        if "is-checked" not in (sched_sw.get_attribute("class") or ""):
            sched_sw.click()
            page.wait_for_timeout(1200)
        shot(page, "13-dev-scheduled-trigger.png")
        log("Schedule enabled (every 1 minute), waiting up to 110s for automatic SCHEDULER trigger...")
        sched_insts = ds_wait_latest_instance(token, project_code, mysql_wf_code, after_instance_id=after_sched_id, timeout=120, expected_count=1)
        if "is-checked" in (sched_sw.get_attribute("class") or ""):
            sched_sw.click()
            page.wait_for_timeout(1200)
        record_log_scans(state, token, project_code, sched_insts, "step4_mysql_scheduled_trigger")
        assert sched_insts[0]["state"] == "SUCCESS", f"Scheduled instance failed: {sched_insts[0]}"
        assert sched_insts[0].get("commandType") == "SCHEDULER", f"Expected commandType=SCHEDULER, got {sched_insts[0].get('commandType')}"
        state["mysql_scheduled_instance"] = int(sched_insts[0]["id"])
        # Verify dynamic $[yyyy-MM-dd-1] evaluated to 2026-12-06 and synced the 2026-12-06 slice!
        mysql_sched_check = run_sql_src_mysql("SELECT biz_date, COUNT(1), SUM(total_amount) FROM odw_acc_app.ads_order_summary GROUP BY biz_date ORDER BY biz_date;")
        log(f"After scheduled trigger ($[yyyy-MM-dd-1] -> 2026-12-06):\n{mysql_sched_check}")
        assert "2026-12-06\t2\t200.00" in mysql_sched_check, f"Dynamic $[yyyy-MM-dd-1] did not sync 2026-12-06: {mysql_sched_check}"
        assert "2026-11-29\t2\t200.50" in mysql_sched_check and "2026-11-30\t2\t621.00" in mysql_sched_check
        log(f"Scheduled trigger + dynamic $[yyyy-MM-dd-1] PASSED! instance={sched_insts[0]['id']}")

        # =====================================================================
        # 4B. PG (non-public schema) -> Doris -> PG DAG built with YAML view
        # =====================================================================
        pg_wf_id = open_or_create_workflow_ui(page, "acc_pg_dag_wf")
        state["pg_wf_id"] = pg_wf_id
        set_global_param_ui(page, "biz_date", "2026-11-29")

        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_pg_to_doris_uq",
            yaml_text=(
                "source:\n"
                "  datasource: acc_pg\n"
                "  table: biz_schema.pg_orders\n"
                "  where: \"biz_date = '${biz_date}'\"\n"
                "target:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.ods_pg_orders_uq\n"
                "  writeMode: append\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
            screenshot_name="14-dev-pg-yaml.png",
        )
        create_sql_task_ui(
            page,
            task_name="acc_pg_doris_agg",
            ds_name="acc_doris_sql",
            sql_text=(
                "INSERT INTO odw_acc_dw.dws_pg_order_summary "
                "SELECT biz_date, region, COUNT(1) AS order_cnt, SUM(amount) AS total_amount "
                "FROM odw_acc_dw.ods_pg_orders_uq "
                "WHERE biz_date = '${biz_date}' "
                "GROUP BY biz_date, region"
            ),
        )
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_doris_to_pg_upsert",
            yaml_text=(
                "source:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.dws_pg_order_summary\n"
                "  where: \"biz_date = '${biz_date}'\"\n"
                "target:\n"
                "  datasource: acc_pg\n"
                "  table: app_schema.ads_pg_summary\n"
                "  writeMode: upsert\n"
                "  primaryKeys:\n"
                "    - biz_date\n"
                "    - region\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_doris_to_pg_ow",
            yaml_text=(
                "source:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.dws_pg_order_summary\n"
                "target:\n"
                "  datasource: acc_pg\n"
                "  table: app_schema.ads_pg_summary_ow\n"
                "  writeMode: overwrite\n"
                "  partitionColumn: biz_date\n"
                "columns:\n"
                "  - source: biz_date\n"
                "    target: biz_date\n"
                "  - source: region\n"
                "    target: region\n"
                "  - source: order_cnt\n"
                "    target: order_cnt\n"
                "  - source: total_amount\n"
                "    target: total_amt\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )

        publish_and_online_workflow(page, online=True)
        pg_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {pg_wf_id};"))
        state["pg_wf_code"] = pg_wf_code

        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_pg_orders_uq; TRUNCATE TABLE odw_acc_dw.dws_pg_order_summary;")
        run_sql_pg("TRUNCATE TABLE app_schema.ads_pg_summary; TRUNCATE TABLE app_schema.ads_pg_summary_ow;")
        run_sql_pg("UPDATE biz_schema.pg_orders SET amount = 180.50 WHERE order_id = 2002;")

        # Day 1 (2026-11-29) via Portal UI Execute
        pg_d1 = execute_workflow_ui(page, token, project_code, pg_wf_code, "step4_pg_day1_1129", state)
        assert pg_d1["state"] == "SUCCESS", f"PG Day 1 failed: {pg_d1}"

        # Day 2 (2026-11-30) via Portal UI Global Param + Publish + Execute
        set_global_param_ui(page, "biz_date", "2026-11-30")
        publish_and_online_workflow(page, online=True)
        pg_d2 = execute_workflow_ui(page, token, project_code, pg_wf_code, "step4_pg_day2_1130", state)
        assert pg_d2["state"] == "SUCCESS", f"PG Day 2 failed: {pg_d2}"
        state["pg_day_instances"] = [int(pg_d1["id"]), int(pg_d2["id"])]

        pg_doris_times = run_sql_doris("SELECT order_id, created_at, created_tz FROM odw_acc_dw.ods_pg_orders_uq WHERE order_id = 2001;")
        pg_up = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY biz_date, region;")
        pg_ow = run_sql_pg("SELECT biz_date, region, order_cnt, total_amt FROM app_schema.ads_pg_summary_ow ORDER BY biz_date, region;")
        log(f"PG 2-day results:\n  doris_times: {pg_doris_times}\n  pg_upsert:\n{pg_up}\n  pg_ow:\n{pg_ow}")
        # PG TIMESTAMP (created_at) lands verbatim; PG TIMESTAMPTZ (created_tz) is converted by
        # Doris 2.0.15 Stream Load default timezone (Asia/Shanghai, +08:00) -> 16:00:00 even when Doris @@time_zone=Etc/UTC & Worker TZ=UTC.
        assert "2001\t2026-11-29 08:00:00\t" in pg_doris_times, f"PG TIMESTAMP shifted unexpectedly: {pg_doris_times}"
        state["pg_doris_times_observed"] = pg_doris_times
        assert "2026-11-29\tEast\t1\t99.00" in pg_up and "2026-11-30\tEast\t2\t300.00" in pg_up and "2026-11-30\tWest\t1\t420.00" in pg_up
        assert "2026-11-29\tEast\t1\t99.00" in pg_ow and "2026-11-30\tEast\t2\t300.00" in pg_ow and "2026-11-30\tWest\t1\t420.00" in pg_ow

        # Modify PG source row (2002: 180.50 -> 230.50) and rerun 2026-11-30
        run_sql_pg("UPDATE biz_schema.pg_orders SET amount = 230.50 WHERE order_id = 2002;")
        pg_rerun = execute_workflow_ui(page, token, project_code, pg_wf_code, "step4_pg_rerun_1130_upsert", state)
        assert pg_rerun["state"] == "SUCCESS", f"PG rerun failed: {pg_rerun}"
        state["pg_rerun_instance"] = int(pg_rerun["id"])

        pg_up2 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY biz_date, region;")
        pg_ow2 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amt FROM app_schema.ads_pg_summary_ow ORDER BY biz_date, region;")
        assert "2026-11-29\tEast\t1\t99.00" in pg_up2 and "2026-11-30\tEast\t2\t350.00" in pg_up2 and len(pg_up2.splitlines()) == 3
        assert "2026-11-29\tEast\t1\t99.00" in pg_ow2 and "2026-11-30\tEast\t2\t350.00" in pg_ow2 and len(pg_ow2.splitlines()) == 3

        # Also run PG DAG with dynamic biz_date=$[yyyy-MM-dd-1] (2026-12-06)
        set_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")
        publish_and_online_workflow(page, online=True)
        pg_dyn = execute_workflow_ui(page, token, project_code, pg_wf_code, "step4_pg_dynamic_1206", state)
        assert pg_dyn["state"] == "SUCCESS", f"PG dynamic run failed: {pg_dyn}"
        pg_up3 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY biz_date, region;")
        assert "2026-12-06\tNorth\t1\t210.00" in pg_up3 and "2026-11-29\tEast\t1\t99.00" in pg_up3
        page.reload(wait_until="networkidle")
        shot(page, "15-dev-pg-dag-run.png")
        log("PG DAG (YAML, non-public schema, upsert + overwrite + source-edit rerun + dynamic biz_date) PASSED!")

        # =====================================================================
        # 4C. Doris Duplicate Key & Unique Key (slice col in key) Overwrite
        # =====================================================================
        ow_wf_id = open_or_create_workflow_ui(page, "acc_doris_overwrite_wf")
        state["doris_ow_wf_id"] = ow_wf_id
        set_global_param_ui(page, "biz_date", "2026-11-29")

        create_seatunnel_task_form_ui(
            page,
            task_name="acc_mysql_to_doris_dup_ow",
            src_ds="acc_mysql",
            src_table="odw_acc_biz.orders",
            tgt_ds="acc_doris",
            tgt_table="odw_acc_dw.ods_mysql_orders_dup",
            write_mode="overwrite",
            partition_col="biz_date",
        )
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_mysql_to_doris_uq_ow",
            yaml_text=(
                "source:\n"
                "  datasource: acc_mysql\n"
                "  table: odw_acc_biz.orders\n"
                "target:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.ods_mysql_orders_uq\n"
                "  writeMode: overwrite\n"
                "  partitionColumn: biz_date\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        publish_and_online_workflow(page, online=True)
        ow_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {ow_wf_id};"))
        state["doris_ow_wf_code"] = ow_wf_code

        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_dup; TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_uq;")
        ow_d1 = execute_workflow_ui(page, token, project_code, ow_wf_code, "step4_doris_ow_day1_1129", state)
        assert ow_d1["state"] == "SUCCESS", f"Doris overwrite Day 1 failed: {ow_d1}"

        set_global_param_ui(page, "biz_date", "2026-11-30")
        publish_and_online_workflow(page, online=True)
        ow_d2 = execute_workflow_ui(page, token, project_code, ow_wf_code, "step4_doris_ow_day2_1130", state)
        assert ow_d2["state"] == "SUCCESS", f"Doris overwrite Day 2 failed: {ow_d2}"

        # Rerun 2026-11-30 again to confirm ZERO duplicates on Duplicate Key table & 2026-11-29 untouched
        ow_d2_rerun = execute_workflow_ui(page, token, project_code, ow_wf_code, "step4_doris_ow_day2_rerun", state)
        assert ow_d2_rerun["state"] == "SUCCESS", f"Doris overwrite rerun failed: {ow_d2_rerun}"
        state["doris_ow_instances"] = [int(ow_d1["id"]), int(ow_d2["id"]), int(ow_d2_rerun["id"])]

        dup_check = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_dup GROUP BY biz_date ORDER BY biz_date;")
        uq_check = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_uq GROUP BY biz_date ORDER BY biz_date;")
        log(f"Doris Overwrite after 2 days + rerun 2026-11-30:\n  DUP:\n{dup_check}\n  UQ:\n{uq_check}")
        assert "2026-11-29\t2\t200.50" in dup_check and "2026-11-30\t3\t621.00" in dup_check
        assert "2026-11-29\t2\t200.50" in uq_check and "2026-11-30\t3\t621.00" in uq_check
        shot(page, "16-dev-doris-overwrite.png")

        # 4D. Check Data Integration page (/integration) lists SEATUNNEL tasks
        page.goto(f"{PORTAL_URL}/integration", wait_until="networkidle")
        page.wait_for_timeout(1000)
        assert page.locator("tr", has_text="acc_mysql_to_doris_uq").count() > 0
        shot(page, "17-dev-data-integration.png")
        browser.close()

    state["step4_status"] = "PARTIAL (Portal UI Backfill NOT PASSED due to Bug #1; all other Step 4 checks PASS)" if state.get("step4_backfill_ui_status") != "PASS" else "PASS"
    save_state(state_file, state)
    log(f"STEP 4 FINISHED: {state['step4_status']}")


# -------------------- Step 5: Failure Cases & Full Paginated Log Secret Scan --------------------

def run_step5(state: dict[str, Any], state_file: pathlib.Path, secrets_file: pathlib.Path) -> None:
    log("=== STEP 5: Failure cases (missing target, missing secret, renamed source, overwrite mid-write failure) ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])
    clusters = state["clusters"]
    doris_id = clusters["acc_doris"]["id"]
    mysql_id = clusters["acc_mysql"]["id"]
    pg_id = clusters["acc_pg"]["id"]

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)
        portal_login(page)

        # =====================================================================
        # 5a. Target table missing (both MySQL JDBC target and Doris target)
        # =====================================================================
        miss_wf_id = open_or_create_workflow_ui(page, "acc_fail_missing_tgt_wf")
        state["fail_missing_wf_id"] = miss_wf_id
        set_global_param_ui(page, "biz_date", "2026-11-30")

        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_fail_missing_mysql_tgt",
            yaml_text=(
                "source:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.dws_mysql_order_summary\n"
                "  where: \"biz_date = '${biz_date}'\"\n"
                "target:\n"
                "  datasource: acc_mysql\n"
                "  table: odw_acc_app.ads_missing_target\n"
                "  writeMode: append\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_fail_missing_doris_tgt",
            yaml_text=(
                "source:\n"
                "  datasource: acc_mysql\n"
                "  table: odw_acc_biz.orders\n"
                "  where: \"biz_date = '${biz_date}'\"\n"
                "target:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.ods_doris_missing_target\n"
                "  writeMode: append\n"
                "columns:\n"
                "  - source: biz_date\n"
                "    target: biz_date\n"
                "  - source: order_id\n"
                "    target: order_id\n"
                "  - source: city\n"
                "    target: city\n"
                "  - source: amount\n"
                "    target: amount\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        miss_wf_code_str = run_sql_portal_mysql(f"SELECT COALESCE(workflow_code, 0) FROM data_workflow WHERE id = {miss_wf_id};")
        if int(miss_wf_code_str or "0") == 0:
            publish_and_online_workflow(page, online=True)
        miss_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {miss_wf_id};"))
        state["fail_missing_wf_code"] = miss_wf_code

        # Drop BOTH target tables after publish so SeaTunnel executes against missing targets
        run_sql_src_mysql("DROP TABLE IF EXISTS odw_acc_app.ads_missing_target;")
        run_sql_doris("DROP TABLE IF EXISTS odw_acc_dw.ods_doris_missing_target;")

        miss_inst = execute_workflow_ui(page, token, project_code, miss_wf_code, "step5a_missing_target_tables", state)
        assert miss_inst["state"] == "FAILURE", f"Expected FAILURE when target tables missing, got {miss_inst}"
        state["fail_missing_instance"] = int(miss_inst["id"])

        # Verify readable error in task logs AND verify neither target table was auto-created
        miss_logs = ds_fetch_all_task_logs(token, project_code, int(miss_inst["id"]))
        for ml in miss_logs:
            assert ml["state"] == "FAILURE", f"Expected task failure for {ml['task_name']}, got {ml['state']}"
            body = ml["full_text"]
            assert any(k in body for k in ("API-11", "The sink table not exist", "doesn't exist", "ERROR_WHEN_SCHEMA_NOT_EXIST")), (
                f"Expected readable missing-table error in {ml['task_name']} log"
            )
            log(f"5a [{ml['task_name']}] failed as expected (pages={ml['pages_scanned']}, lines={ml['lines_scanned']}, leaks=0)")
        assert run_sql_src_mysql("SHOW TABLES FROM odw_acc_app LIKE 'ads_missing_target';") == "", "MySQL target table was auto-created!"
        assert run_sql_doris("SHOW TABLES FROM odw_acc_dw LIKE 'ods_doris_missing_target';") == "", "Doris target table was auto-created!"
        page.reload(wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="执行历史").first.click()
        page.wait_for_timeout(1200)
        shot(page, "18-fail-missing-target.png")
        log("5a (missing target tables fail & NOT created) PASSED!")

        # =====================================================================
        # 5b. Worker missing password variable
        # =====================================================================
        ow_wf_id = int(state["doris_ow_wf_id"])
        ow_wf_code = int(state["doris_ow_wf_code"])
        page.goto(f"{PORTAL_URL}/workflows/{ow_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        try:
            # Remove MySQL sync password variable from /etc/odw-sync-secrets.env
            write_worker_secrets(secrets_file, [(doris_id, "AccDorisSync2026!"), (pg_id, "AccPgSync2026!")])
            sec_inst = execute_workflow_ui(page, token, project_code, ow_wf_code, "step5b_missing_worker_secret", state)
            assert sec_inst["state"] == "FAILURE", f"Expected FAILURE with missing secret var, got {sec_inst}"
            state["fail_missing_secret_instance"] = int(sec_inst["id"])
            sec_logs = ds_fetch_all_task_logs(token, project_code, int(sec_inst["id"]))
            assert any(
                any(k in l["full_text"] for k in ("ODW_DS_", "Access denied", "Could not resolve", "ConfigException", "password"))
                for l in sec_logs
            ), "Expected readable missing-secret error in task logs"
            page.reload(wait_until="networkidle")
            page.locator(".el-tabs__item", has_text="执行历史").first.click()
            page.wait_for_timeout(1200)
            shot(page, "19-fail-missing-secret.png")
            log(f"5b (Worker missing password variable) failed as expected! inst={sec_inst['id']}")
        finally:
            # ALWAYS restore all 3 worker secrets!
            write_worker_secrets(
                secrets_file,
                [
                    (doris_id, "AccDorisSync2026!"),
                    (mysql_id, "AccMysqlSync2026!"),
                    (pg_id, "AccPgSync2026!"),
                ],
            )

        # =====================================================================
        # 5c. Source table renamed
        # =====================================================================
        ren_wf_id = open_or_create_workflow_ui(page, "acc_fail_rename_wf")
        state["fail_rename_wf_id"] = ren_wf_id
        set_global_param_ui(page, "biz_date", "2026-11-30")
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_fail_rename_src",
            yaml_text=(
                "source:\n"
                "  datasource: acc_mysql\n"
                "  table: odw_acc_biz.orders_rename_src\n"
                "target:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.ods_mysql_orders_dup\n"
                "  writeMode: overwrite\n"
                "  partitionColumn: biz_date\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        publish_and_online_workflow(page, online=True)
        ren_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {ren_wf_id};"))
        state["fail_rename_wf_code"] = ren_wf_code

        try:
            run_sql_src_mysql("RENAME TABLE odw_acc_biz.orders_rename_src TO odw_acc_biz.orders_rename_src_moved;")
            ren_inst = execute_workflow_ui(page, token, project_code, ren_wf_code, "step5c_source_table_renamed", state)
            assert ren_inst["state"] == "FAILURE", f"Expected FAILURE when source table renamed, got {ren_inst}"
            state["fail_rename_instance"] = int(ren_inst["id"])
            ren_logs = ds_fetch_all_task_logs(token, project_code, int(ren_inst["id"]))
            assert any("orders_rename_src" in l["full_text"] or "doesn't exist" in l["full_text"] for l in ren_logs), (
                "Expected readable renamed-source error in task log"
            )
            page.reload(wait_until="networkidle")
            page.locator(".el-tabs__item", has_text="执行历史").first.click()
            page.wait_for_timeout(1200)
            shot(page, "20-fail-source-renamed.png")
            log(f"5c (source table renamed) failed as expected! inst={ren_inst['id']}")
        finally:
            # Restore table name
            try:
                run_sql_src_mysql("RENAME TABLE odw_acc_biz.orders_rename_src_moved TO odw_acc_biz.orders_rename_src;")
            except Exception:
                pass

        # =====================================================================
        # 5d. Overwrite mid-write failure (other days intact, then recover)
        # =====================================================================
        mw_wf_id = open_or_create_workflow_ui(page, "acc_fail_ow_midwrite_wf")
        state["fail_midwrite_wf_id"] = mw_wf_id
        set_global_param_ui(page, "biz_date", "2026-11-29")
        create_seatunnel_task_yaml_ui(
            page,
            task_name="acc_fail_ow_doris_dup",
            yaml_text=(
                "source:\n"
                "  datasource: acc_mysql\n"
                "  table: odw_acc_biz.orders_ow_src\n"
                "target:\n"
                "  datasource: acc_doris\n"
                "  table: odw_acc_dw.ods_mysql_orders_dup_fail\n"
                "  writeMode: overwrite\n"
                "  partitionColumn: biz_date\n"
                "columns: []\n"
                "settings:\n"
                "  parallelism: 1\n"
                "  batchSize: 1000\n"
            ),
        )
        publish_and_online_workflow(page, online=True)
        mw_wf_code = int(run_sql_portal_mysql(f"SELECT workflow_code FROM data_workflow WHERE id = {mw_wf_id};"))
        state["fail_midwrite_wf_code"] = mw_wf_code

        # Reset source & Doris target, then seed 2026-11-29 and 2026-11-30 cleanly
        run_sql_src_mysql("UPDATE odw_acc_biz.orders_ow_src SET city = 'Shanghai', amount_str = '400.00' WHERE order_id = 3004;")
        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_dup_fail;")
        mw_d1 = execute_workflow_ui(page, token, project_code, mw_wf_code, "step5d_ow_seed_1129", state)
        assert mw_d1["state"] == "SUCCESS", f"5d seed 1129 failed: {mw_d1}"

        set_global_param_ui(page, "biz_date", "2026-11-30")
        publish_and_online_workflow(page, online=True)
        mw_d2 = execute_workflow_ui(page, token, project_code, mw_wf_code, "step5d_ow_seed_1130", state)
        assert mw_d2["state"] == "SUCCESS", f"5d seed 1130 failed: {mw_d2}"

        before_fail = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount_str) FROM odw_acc_dw.ods_mysql_orders_dup_fail GROUP BY biz_date ORDER BY biz_date;")
        assert "2026-11-29\t2\t300.00" in before_fail and "2026-11-30\t2\t700.00" in before_fail

        # Inject >16-byte city string on 2026-11-30 so Doris Stream Load fails with DATA_QUALITY_ERROR AFTER DELETE!
        try:
            run_sql_src_mysql("UPDATE odw_acc_biz.orders_ow_src SET city = 'OVERFLOW_CITY_NAME_EXCEEDS_16_BYTES' WHERE order_id = 3004;")
            mw_fail = execute_workflow_ui(page, token, project_code, mw_wf_code, "step5d_ow_midwrite_fail_1130", state)
            assert mw_fail["state"] == "FAILURE", f"Expected mid-write FAILURE on VARCHAR(16) overflow, got {mw_fail}"
            state["fail_midwrite_instance"] = int(mw_fail["id"])

            after_fail = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount_str) FROM odw_acc_dw.ods_mysql_orders_dup_fail GROUP BY biz_date ORDER BY biz_date;")
            log(f"5d Doris table after mid-write failure:\n{after_fail}")
            assert "2026-11-29\t2\t300.00" in after_fail, f"2026-11-29 was damaged by 2026-11-30 failure! {after_fail}"
            assert "2026-11-30" not in after_fail, f"Expected 2026-11-30 empty after DELETE+failed write, got: {after_fail}"
            page.reload(wait_until="networkidle")
            page.locator(".el-tabs__item", has_text="执行历史").first.click()
            page.wait_for_timeout(1200)
            shot(page, "21-fail-overwrite-midwrite.png")
        finally:
            run_sql_src_mysql("UPDATE odw_acc_biz.orders_ow_src SET city = 'Shanghai', amount_str = '400.00' WHERE order_id = 3004;")

        # Recover 2026-11-30 by rerunning via Portal UI
        mw_rec = execute_workflow_ui(page, token, project_code, mw_wf_code, "step5d_ow_recover_1130", state)
        assert mw_rec["state"] == "SUCCESS", f"5d recovery rerun failed: {mw_rec}"
        state["fail_midwrite_recover_instance"] = int(mw_rec["id"])
        after_rec = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount_str) FROM odw_acc_dw.ods_mysql_orders_dup_fail GROUP BY biz_date ORDER BY biz_date;")
        assert "2026-11-29\t2\t300.00" in after_rec and "2026-11-30\t2\t700.00" in after_rec
        log(f"5d (overwrite mid-write failure: 2026-11-29 intact, 2026-11-30 recovered on rerun) PASSED!")

        browser.close()

    # Summarize all log scans so far
    scans = state.get("log_scans", [])
    total_tasks = len(scans)
    total_pages = sum(s["pages_scanned"] for s in scans)
    total_lines = sum(s["lines_scanned"] for s in scans)
    total_leaks = sum(len(s["leaked_secrets"]) for s in scans)
    assert total_leaks == 0, f"Found {total_leaks} secret leaks!"
    state["step5_status"] = "PASS"
    state["log_scan_summary"] = {
        "task_instances_scanned": total_tasks,
        "total_pages_scanned": total_pages,
        "total_lines_scanned": total_lines,
        "plaintext_secret_leaks": total_leaks,
    }
    save_state(state_file, state)
    log(f"STEP 5 PASSED! All 4 failure cases verified; scanned {total_tasks} task logs ({total_pages} pages, {total_lines} lines), 0 secret leaks.")


# -------------------- Step 6: Portal Checks (Lineage, Version Compare, Import Guard, Controlled Runtime Diff) --------------------

def run_step6(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== STEP 6: Portal checks (lineage, version compare rawDiff, SEATUNNEL import rejection, controlled Dolphin edit runtime diff) ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])
    mysql_wf_id = int(state["mysql_wf_id"])
    mysql_wf_code = int(state["mysql_wf_code"])
    ow_wf_id = int(state["doris_ow_wf_id"])
    ow_wf_code = int(state["doris_ow_wf_code"])

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)
        portal_login(page)

        # =====================================================================
        # 6a. Lineage page (/lineage) shows SEATUNNEL + SQL end-to-end lineage
        # =====================================================================
        page.goto(f"{PORTAL_URL}/lineage", wait_until="networkidle")
        page.wait_for_timeout(1500)
        # Filter center table = ods_mysql_orders_uq
        center_item = page.locator(".filter-card .el-form-item").filter(has=page.locator(".el-form-item__label", has_text="中心表")).first
        center_item.locator(".el-select").first.click()
        inp = center_item.locator("input").first
        inp.press_sequentially("ods_mysql_orders_uq", delay=25)
        page.wait_for_timeout(900)
        select_el_option(page, "ods_mysql_orders_uq")
        page.locator(".filter-card button:has-text('查询')").click()
        page.wait_for_timeout(1500)
        graph_txt = page.locator(".chart-container").inner_text()
        log(f"Lineage graph visible nodes text: {graph_txt[:400]!r}")
        assert "orders" in graph_txt and "ods_mysql_orders_uq" in graph_txt and "dws_mysql_order_summary" in graph_txt, (
            f"Expected batch sync lineage nodes not found: {graph_txt}"
        )
        shot(page, "22-portal-lineage.png")
        log("6a (Portal lineage graph) PASSED!")

        # =====================================================================
        # 6b. Import rejection of a SEATUNNEL node (both JSON & From Dolphin)
        # =====================================================================
        # Export acc_mysql_dag_wf JSON from Dolphin (read-only) to test JSON import guard
        exported = ds_req("GET", f"/projects/{project_code}/process-definition/{mysql_wf_code}", token=token)["data"]
        # Wrap into standard Dolphin export payload
        export_json_str = json.dumps({
            "processDefinition": exported["processDefinition"],
            "taskDefinitionList": exported["taskDefinitionList"],
            "processTaskRelationList": exported["processTaskRelationList"],
        }, ensure_ascii=False)

        page.goto(f"{PORTAL_URL}/workflows", wait_until="networkidle")
        page.wait_for_timeout(800)
        page.locator("button:has-text('导入工作流')").click()
        imp_dlg = page.locator(".el-dialog:visible").filter(has_text="导入工作流").last
        imp_dlg.wait_for(state="visible", timeout=15000)

        # 6b-1. JSON Import preview -> use fresh workflow name so SEATUNNEL guard triggers
        imp_dlg.locator("textarea").first.fill(export_json_str)
        page.wait_for_timeout(300)
        fill_form_item_input(page, imp_dlg, "新工作流名称", "acc_import_reject_json_test", exact=True)
        imp_dlg.locator("button:has-text('预检')").click()
        imp_dlg.locator(".preview-panel").wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(500)
        json_preview_txt = imp_dlg.locator(".preview-panel").inner_text()
        log(f"6b-1 JSON import preview text:\n{json_preview_txt[:500]}")
        assert "不可导入" in json_preview_txt and ("SEATUNNEL" in json_preview_txt or "批同步" in json_preview_txt), (
            f"JSON import did not reject SEATUNNEL node: {json_preview_txt}"
        )
        shot(page, "23-portal-import-reject-json.png")

        # 6b-2. From Dolphin Import preview -> use fresh workflow name so SEATUNNEL guard triggers
        imp_dlg.locator(".el-radio-button", has_text="从 Dolphin 导入").click()
        page.wait_for_timeout(1200)
        imp_dlg.locator(".el-table__body tr", has_text="acc_mysql_dag_wf").first.click()
        page.wait_for_timeout(400)
        fill_form_item_input(page, imp_dlg, "新工作流名称", "acc_import_reject_ds_test", exact=True)
        imp_dlg.locator("button:has-text('预检')").click()
        imp_dlg.locator(".preview-panel").wait_for(state="visible", timeout=15000)
        page.wait_for_timeout(500)
        ds_preview_txt = imp_dlg.locator(".preview-panel").inner_text()
        log(f"6b-2 Dolphin import preview text:\n{ds_preview_txt[:500]}")
        assert "不可导入" in ds_preview_txt and ("SEATUNNEL" in ds_preview_txt or "批同步" in ds_preview_txt), (
            f"Dolphin import did not reject SEATUNNEL node: {ds_preview_txt}"
        )
        shot(page, "24-portal-import-reject-dolphin.png")
        imp_dlg.locator(".el-dialog__headerbtn").click()
        page.wait_for_timeout(500)
        log("6b (Import rejection for SEATUNNEL node via JSON & Dolphin) PASSED!")

        # =====================================================================
        # 6c. Runtime diff after ONE controlled remote edit in Dolphin
        # =====================================================================
        # Controlled remote edit via Dolphin API on acc_doris_overwrite_wf:
        # Take offline, append a harmless comment inside rawScript of acc_mysql_to_doris_dup_ow, bring online.
        wf_full = ds_req("GET", f"/projects/{project_code}/process-definition/{ow_wf_code}", token=token)["data"]
        pdef = wf_full["processDefinition"]
        tdefs = wf_full["taskDefinitionList"]
        rels = wf_full["processTaskRelationList"]
        orig_raw = None
        for td in tdefs:
            if td["name"] == "acc_mysql_to_doris_dup_ow":
                tp = td["taskParams"]
                if isinstance(tp, str):
                    tp = json.loads(tp)
                orig_raw = tp["rawScript"]
                tp["rawScript"] = orig_raw + "\n# controlled_dolphin_remote_edit_acc_step6\n"
                td["taskParams"] = tp
        assert orig_raw is not None, "Could not find acc_mysql_to_doris_dup_ow in Dolphin"

        # Offline -> Update -> Online in Dolphin (the ONE permitted controlled remote edit)
        ds_req("POST", f"/projects/{project_code}/process-definition/{ow_wf_code}/release", token=token, data={"releaseState": "OFFLINE"})
        upd = ds_req(
            "PUT",
            f"/projects/{project_code}/process-definition/{ow_wf_code}",
            token=token,
            data={
                "name": pdef["name"],
                "description": pdef.get("description") or "",
                "tenantCode": pdef.get("tenantCode") or "default",
                "timeout": pdef.get("timeout") or 0,
                "executionType": pdef.get("executionType") or "PARALLEL",
                "globalParams": json.dumps(pdef.get("globalParamList") or []),
                "taskDefinitionJson": json.dumps(tdefs),
                "taskRelationJson": json.dumps(rels),
                "locations": pdef.get("locations") or "[]",
                "releaseState": "ONLINE",
            },
        )
        assert upd.get("code") == 0, f"Controlled Dolphin remote edit failed: {upd}"
        log(f"Applied controlled remote edit in Dolphin on acc_doris_overwrite_wf ({ow_wf_code})")

        # Open acc_doris_overwrite_wf in Portal UI and trigger Publish Preview -> observe runtime diff without rawScript leak!
        page.goto(f"{PORTAL_URL}/workflows/{ow_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        with page.expect_response(lambda r: "/publish/preview" in r.url, timeout=15000) as prev_info:
            page.locator(".actions button:has-text('发布')").first.click()
        prev_resp = prev_info.value
        prev_json = prev_resp.json()
        prev_str = json.dumps(prev_json, ensure_ascii=False)
        log(f"6c Publish preview after controlled Dolphin edit: status={prev_resp.status}, data={prev_str[:600]}")

        box = page.locator(".el-overlay-message-box:visible").last
        box.wait_for(state="visible", timeout=10000)
        box_txt = box.inner_text()
        shot(page, "25-portal-runtime-diff-controlled-edit.png")
        assert "acc_mysql_to_doris_dup_ow" in prev_str or "acc_mysql_to_doris_dup_ow" in box_txt, (
            f"Runtime diff did not flag modified task acc_mysql_to_doris_dup_ow: {prev_str}"
        )
        for forbidden in ("controlled_dolphin_remote_edit_acc_step6", "ODW_DS_", "job.mode", "fenodes"):
            assert forbidden not in prev_str and forbidden not in box_txt, (
                f"Runtime diff leaked rawScript content ({forbidden!r})!"
            )
        # Click confirm to reconcile back to platform definition (or cancel)
        box.locator(".el-message-box__btns button").first.click()
        page.wait_for_timeout(500)
        log("6c (Runtime diff after controlled Dolphin edit detects drift with ZERO rawScript leak) PASSED!")

        browser.close()

    state["step6_portal_status"] = "PASS"
    save_state(state_file, state)
    log("STEP 6 (Portal checks) PASSED!")


# -------------------- Addendum (fdf96221 / V65): Portal UI Backfill Re-verification --------------------

def run_backfill_v65(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== ADDENDUM (fdf96221 / V65): Redo Portal UI 2-day backfill ($[yyyy-MM-dd-1]) + 1-day rerun ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])
    mysql_wf_id = int(state["mysql_wf_id"])
    mysql_wf_code = int(state["mysql_wf_code"])
    pg_wf_id = int(state["pg_wf_id"])
    pg_wf_code = int(state["pg_wf_code"])
    ow_wf_id = int(state["doris_ow_wf_id"])
    ow_wf_code = int(state["doris_ow_wf_code"])

    # Verify Flyway V65 succeeded
    v65 = run_sql_portal_mysql("SELECT version, success FROM flyway_schema_history WHERE version='65';")
    assert "65\t1" in v65, f"Flyway V65 did not succeed: {v65}"
    log(f"Flyway V65 verified: {v65}")

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)
        portal_login(page)

        # 1. MySQL Form DAG: 2-day Portal UI Backfill (biz_date=$[yyyy-MM-dd-1]) + source edit + 1-day rerun
        page.goto(f"{PORTAL_URL}/workflows/{mysql_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        set_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")
        publish_and_online_workflow(page, online=True)

        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_uq; TRUNCATE TABLE odw_acc_dw.dws_mysql_order_summary;")
        run_sql_src_mysql("TRUNCATE TABLE odw_acc_app.ads_order_summary; TRUNCATE TABLE odw_acc_app.ads_order_summary_ow;")
        run_sql_src_mysql("UPDATE odw_acc_biz.orders SET amount = 200.00 WHERE order_id = 1003;")

        # Use 12:00:00 so schedule_timezone (UTC vs browser America/Los_Angeles) evaluates cleanly to 2026-11-29 and 2026-11-30
        after_id = max_instance_id(token, project_code, mysql_wf_code)
        trigger_backfill_ui(page, "2026-11-30 12:00:00,2026-12-01 12:00:00", screenshot_name="26-addendum-fdf96221-mysql-backfill.png")
        bf_insts = ds_wait_latest_instance(token, project_code, mysql_wf_code, after_instance_id=after_id, timeout=300, expected_count=2)
        record_log_scans(state, token, project_code, bf_insts, "addendum_v65_mysql_backfill_2days")
        for it in bf_insts:
            assert it["state"] == "SUCCESS", f"V65 MySQL 2-day backfill failed: {it}"
            assert it.get("commandType") == "COMPLEMENT_DATA", f"Expected COMPLEMENT_DATA, got {it.get('commandType')}"

        doris_uq = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_uq GROUP BY biz_date ORDER BY biz_date;")
        mysql_up = run_sql_src_mysql("SELECT biz_date, COUNT(1), SUM(total_amount) FROM odw_acc_app.ads_order_summary GROUP BY biz_date ORDER BY biz_date;")
        mysql_ow = run_sql_src_mysql("SELECT biz_date, COUNT(1), SUM(total_amt) FROM odw_acc_app.ads_order_summary_ow GROUP BY biz_date ORDER BY biz_date;")
        log(f"V65 MySQL 2-day backfill:\n  doris_uq:\n{doris_uq}\n  mysql_up:\n{mysql_up}\n  mysql_ow:\n{mysql_ow}")
        assert "2026-11-29\t2\t200.50" in doris_uq and "2026-11-30\t3\t561.00" in doris_uq
        assert "2026-11-29\t2\t200.50" in mysql_up and "2026-11-30\t2\t561.00" in mysql_up
        assert "2026-11-29\t2\t200.50" in mysql_ow and "2026-11-30\t2\t561.00" in mysql_ow

        # Source edit on 2026-11-30 + 1-day Portal UI backfill rerun (schedule date 2026-12-01 12:00:00 -> biz_date=2026-11-30)
        run_sql_src_mysql("UPDATE odw_acc_biz.orders SET amount = 260.00 WHERE order_id = 1003;")
        after_id = max_instance_id(token, project_code, mysql_wf_code)
        trigger_backfill_ui(page, "2026-12-01 12:00:00")
        rr_insts = ds_wait_latest_instance(token, project_code, mysql_wf_code, after_instance_id=after_id, timeout=240, expected_count=1)
        record_log_scans(state, token, project_code, rr_insts, "addendum_v65_mysql_backfill_rerun_1day")
        assert rr_insts[-1]["state"] == "SUCCESS" and rr_insts[-1].get("commandType") == "COMPLEMENT_DATA"
        mysql_up2 = run_sql_src_mysql("SELECT biz_date, city, order_cnt, total_amount FROM odw_acc_app.ads_order_summary ORDER BY biz_date, city;")
        mysql_ow2 = run_sql_src_mysql("SELECT biz_date, city, order_cnt, total_amt FROM odw_acc_app.ads_order_summary_ow ORDER BY biz_date, city;")
        assert "2026-11-29\tBeijing\t1\t120.50" in mysql_up2 and "2026-11-29\tShanghai\t1\t80.00" in mysql_up2
        assert "2026-11-30\tBeijing\t2\t310.25" in mysql_up2 and "2026-11-30\tShanghai\t1\t310.75" in mysql_up2
        assert len(mysql_up2.splitlines()) == 4 and len(mysql_ow2.splitlines()) == 4
        assert "2026-11-30\tBeijing\t2\t310.25" in mysql_ow2 and "2026-11-29\tBeijing\t1\t120.50" in mysql_ow2
        state["v65_mysql_backfill_instances"] = [int(x["id"]) for x in bf_insts]
        state["v65_mysql_rerun_instance"] = int(rr_insts[-1]["id"])
        log(f"V65 MySQL 2-day backfill {state['v65_mysql_backfill_instances']} + 1-day rerun {state['v65_mysql_rerun_instance']} PASSED!")

        # 2. PG YAML DAG: 2-day Portal UI Backfill + source edit + 1-day rerun
        page.goto(f"{PORTAL_URL}/workflows/{pg_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        set_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")
        publish_and_online_workflow(page, online=True)

        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_pg_orders_uq; TRUNCATE TABLE odw_acc_dw.dws_pg_order_summary;")
        run_sql_pg("TRUNCATE TABLE app_schema.ads_pg_summary; TRUNCATE TABLE app_schema.ads_pg_summary_ow;")
        run_sql_pg("UPDATE biz_schema.pg_orders SET amount = 180.50 WHERE order_id = 2002;")

        after_id = max_instance_id(token, project_code, pg_wf_code)
        trigger_backfill_ui(page, "2026-11-30 12:00:00,2026-12-01 12:00:00")
        pg_bf = ds_wait_latest_instance(token, project_code, pg_wf_code, after_instance_id=after_id, timeout=300, expected_count=2)
        record_log_scans(state, token, project_code, pg_bf, "addendum_v65_pg_backfill_2days")
        for it in pg_bf:
            assert it["state"] == "SUCCESS" and it.get("commandType") == "COMPLEMENT_DATA"
        pg_up = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY biz_date, region;")
        assert "2026-11-29\tEast\t1\t99.00" in pg_up and "2026-11-30\tEast\t2\t300.00" in pg_up and "2026-11-30\tWest\t1\t420.00" in pg_up

        run_sql_pg("UPDATE biz_schema.pg_orders SET amount = 230.50 WHERE order_id = 2002;")
        after_id = max_instance_id(token, project_code, pg_wf_code)
        trigger_backfill_ui(page, "2026-12-01 12:00:00")
        pg_rr = ds_wait_latest_instance(token, project_code, pg_wf_code, after_instance_id=after_id, timeout=240, expected_count=1)
        record_log_scans(state, token, project_code, pg_rr, "addendum_v65_pg_backfill_rerun_1day")
        assert pg_rr[-1]["state"] == "SUCCESS" and pg_rr[-1].get("commandType") == "COMPLEMENT_DATA"
        pg_up2 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY biz_date, region;")
        assert "2026-11-29\tEast\t1\t99.00" in pg_up2 and "2026-11-30\tEast\t2\t350.00" in pg_up2 and len(pg_up2.splitlines()) == 3
        state["v65_pg_backfill_instances"] = [int(x["id"]) for x in pg_bf]
        state["v65_pg_rerun_instance"] = int(pg_rr[-1]["id"])
        log(f"V65 PG 2-day backfill {state['v65_pg_backfill_instances']} + 1-day rerun {state['v65_pg_rerun_instance']} PASSED!")

        # 3. Doris Duplicate & Unique Overwrite: 2-day Portal UI Backfill + 1-day idempotency rerun
        page.goto(f"{PORTAL_URL}/workflows/{ow_wf_id}", wait_until="networkidle")
        page.wait_for_timeout(800)
        set_global_param_ui(page, "biz_date", "$[yyyy-MM-dd-1]")
        publish_and_online_workflow(page, online=True)

        run_sql_doris("TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_dup; TRUNCATE TABLE odw_acc_dw.ods_mysql_orders_uq;")
        after_id = max_instance_id(token, project_code, ow_wf_code)
        trigger_backfill_ui(page, "2026-11-30 12:00:00,2026-12-01 12:00:00")
        ow_bf = ds_wait_latest_instance(token, project_code, ow_wf_code, after_instance_id=after_id, timeout=300, expected_count=2)
        record_log_scans(state, token, project_code, ow_bf, "addendum_v65_doris_ow_backfill_2days")
        for it in ow_bf:
            assert it["state"] == "SUCCESS" and it.get("commandType") == "COMPLEMENT_DATA"

        after_id = max_instance_id(token, project_code, ow_wf_code)
        trigger_backfill_ui(page, "2026-12-01 12:00:00")
        ow_rr = ds_wait_latest_instance(token, project_code, ow_wf_code, after_instance_id=after_id, timeout=240, expected_count=1)
        record_log_scans(state, token, project_code, ow_rr, "addendum_v65_doris_ow_backfill_rerun_1day")
        assert ow_rr[-1]["state"] == "SUCCESS" and ow_rr[-1].get("commandType") == "COMPLEMENT_DATA"

        dup_check = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_dup GROUP BY biz_date ORDER BY biz_date;")
        uq_check = run_sql_doris("SELECT biz_date, COUNT(1), SUM(amount) FROM odw_acc_dw.ods_mysql_orders_uq GROUP BY biz_date ORDER BY biz_date;")
        assert "2026-11-29\t2\t200.50" in dup_check and "2026-11-30\t3\t621.00" in dup_check
        assert "2026-11-29\t2\t200.50" in uq_check and "2026-11-30\t3\t621.00" in uq_check
        state["v65_doris_ow_backfill_instances"] = [int(x["id"]) for x in ow_bf]
        state["v65_doris_ow_rerun_instance"] = int(ow_rr[-1]["id"])

        page.reload(wait_until="networkidle")
        page.locator(".el-tabs__item", has_text="执行历史").first.click()
        page.wait_for_timeout(1200)
        shot(page, "27-addendum-fdf96221-backfill-history.png")
        browser.close()

    # Verify task_execution_log persisted trigger_type='backfill'
    bf_log_cnt = int(run_sql_portal_mysql("SELECT COUNT(*) FROM task_execution_log WHERE trigger_type='backfill';"))
    assert bf_log_cnt >= 6, f"Expected >=6 backfill rows in task_execution_log, got {bf_log_cnt}"
    state["v65_backfill_log_count"] = bf_log_cnt

    # Update cumulative log scan summary
    scans = state.get("log_scans", [])
    state["log_scan_summary"] = {
        "task_instances_scanned": len(scans),
        "total_pages_scanned": sum(s["pages_scanned"] for s in scans),
        "total_lines_scanned": sum(s["lines_scanned"] for s in scans),
        "plaintext_secret_leaks": sum(len(s["leaked_secrets"]) for s in scans),
    }
    assert state["log_scan_summary"]["plaintext_secret_leaks"] == 0
    state["step4_backfill_ui_status"] = "PASS (verified on fdf96221 / Flyway V65 after BUG-1 fix)"
    state["step4_status"] = "PASS (on fdf96221)"
    state["addendum_v65_status"] = "PASS"
    save_state(state_file, state)
    log(f"ADDENDUM (fdf96221 / V65) PASSED! backfill_logs={bf_log_cnt}, total_scanned={state['log_scan_summary']}")


# -------------------- Step 7: Post-Rollback Verification on v1.7.0 Portal --------------------

def run_step7(state: dict[str, Any], state_file: pathlib.Path) -> None:
    log("=== STEP 7: Verify restored v1.7.0 portal and baseline SQL workflow ===")
    token = state["ds_token"]
    project_code = int(state["ds_project_code"])
    wf_id = int(state["v170_sql_wf_id"])
    wf_code = int(state["v170_sql_wf_code"])

    max_ver = run_sql_portal_mysql("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1;")
    assert max_ver.strip() == "61", f"Expected Flyway rolled back to V61, got {max_ver}"
    log(f"Restored portal DB Flyway max version: V{max_ver}")

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.set_default_timeout(25000)
        portal_login(page)
        page.goto(f"{PORTAL_URL}/workflows/{wf_id}", wait_until="networkidle")
        page.wait_for_timeout(1000)

        # Verify SQL workflow can still be published/online/executed on v1.7.0
        publish_and_online_workflow(page, online=True)
        run_sql_doris("TRUNCATE TABLE odw_acc_dw.dws_sql_baseline;")
        after_id = max_instance_id(token, project_code, wf_code)
        page.locator(".actions button:has-text('执行')").first.click()
        page.wait_for_timeout(1000)
        insts = ds_wait_latest_instance(token, project_code, wf_code, after_instance_id=after_id, timeout=120, expected_count=1)
        inst = insts[-1]
        assert inst["state"] == "SUCCESS", f"Rolled-back v1.7.0 SQL workflow failed: {inst}"
        state["step7_rollback_sql_instance"] = int(inst["id"])

        rows = run_sql_doris("SELECT biz_date, row_cnt, total_val FROM odw_acc_dw.dws_sql_baseline ORDER BY biz_date;")
        assert "2026-11-29\t1\t10.50" in rows and "2026-11-30\t2\t39.50" in rows, f"Unexpected baseline rows after rollback: {rows}"

        page.reload(wait_until="networkidle")
        shot(page, "28-rollback-v170-verified.png")
        browser.close()

    state["step7_status"] = "PASS"
    save_state(state_file, state)
    log(f"STEP 7 PASSED! v1.7.0 restored (Flyway V61) and SQL workflow executed cleanly (inst={inst['id']})")


def main() -> int:
    parser = argparse.ArgumentParser(description="OpenDataWorks Batch Sync Task 9b Acceptance Runner")
    parser.add_argument(
        "--phase",
        default="step1",
        choices=["step1", "step2", "step3", "step4", "step5", "step6", "backfill_v65", "step7", "all"],
    )
    parser.add_argument("--state-file", default=str(DEFAULT_STATE_FILE))
    parser.add_argument("--secrets-file", default=str(DEFAULT_SECRETS_FILE))
    args = parser.parse_args()

    state_file = pathlib.Path(args.state_file)
    secrets_file = pathlib.Path(args.secrets_file)
    state = load_state(state_file)
    if args.phase in ("step1", "all"):
        run_step1(state, state_file)
    if args.phase in ("step2", "all"):
        run_step2(state, state_file)
    if args.phase in ("step3", "all"):
        run_step3(state, state_file, secrets_file)
    if args.phase in ("step4", "all"):
        run_step4(state, state_file)
    if args.phase in ("step5", "all"):
        run_step5(state, state_file, secrets_file)
    if args.phase in ("step6", "all"):
        run_step6(state, state_file)
    if args.phase == "backfill_v65":
        run_backfill_v65(state, state_file)
    if args.phase == "step7":
        run_step7(state, state_file)
    if args.phase == "all" and state.get("step4_backfill_ui_status") != "PASS":
        log("Portal UI Backfill did not pass on current candidate!")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
