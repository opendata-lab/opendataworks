import json, os, re, sys, time, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, API, PW, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591")
os.makedirs(SHOTS, exist_ok=True)
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()

def shot(page, name):
    p = os.path.join(SHOTS, name + ".png")
    page.screenshot(path=p, full_page=True)
    print(f"[SHOT] {p}")

def dolphin_datasources():
    req = urllib.request.Request(
        "http://127.0.0.1:18312/dolphinscheduler/datasources?pageNo=1&pageSize=50",
        headers={"token": DOLPHIN_TOKEN},
    )
    with urllib.request.urlopen(req) as r:
        return json.loads(r.read())

def run():
    results = {}

    # 0. Setup fin_doris in space 3 (财务) as admin via API (reuse if already exists)
    admin_api = Api("admin")
    st_l, r_l = admin_api.call("GET", "/v1/spaces/3/datasources")
    existing_fin = [d for d in (r_l.get("data") or []) if d.get("clusterName") == "fin_doris"]
    if existing_fin:
        fin_ds_id = existing_fin[0]["id"]
        print("REUSE fin_doris (space 3):", fin_ds_id, existing_fin[0].get("dolphinSyncStatus"), existing_fin[0].get("dolphinSyncError"))
        results["fin_doris_create"] = {"reused": True, "row": existing_fin[0]}
    else:
        st, ds_fin = admin_api.call("POST", "/v1/spaces/3/datasources", {
            "clusterId": 2,
            "clusterName": "fin_doris",
            "sourceType": "DORIS",
            "isDefault": 1,
            "status": "active",
            "accounts": {
                "ADMIN": {"username": "odw_acc_sp_fin_acc", "password": "FinAcc_2026"},
                "DEVELOPER": {"username": "odw_acc_sp_fin_acc", "password": "FinAcc_2026"},
                "VIEWER": {"username": "odw_acc_sp_fin_acc", "password": "FinAcc_2026"},
                "SCHEDULER": {"username": "odw_acc_sp_fin_acc", "password": "FinAcc_2026"},
            },
        })
        print("CREATE fin_doris (space 3):", st, ds_fin)
        fin_ds_id = (ds_fin.get("data") or {}).get("id")
        results["fin_doris_create"] = {"status": st, "resp": ds_fin}

    with sync_playwright() as p:
        b = p.chromium.launch()

        # --- ANCHOR 1 & 2: alice in 销售分析 ---
        ctx_a, page_a = login(b, "alice")
        page_a.goto(BASE + "/datastudio")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_a, "销售分析")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        shot(page_a, "01-upgrade-sales-datasources")
        unsynced_tags = page_a.locator("[data-testid=dolphin-unsynced-tag]").all_inner_texts()
        print("A1 alice datasource list unsynced tags:", unsynced_tags)
        results["a1_ui_unsynced_tags"] = unsynced_tags

        # Edit sales_doris
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        sched_user_input = dlg.locator("input[aria-label='调度用户名']")
        sched_pw_input = dlg.locator("input[aria-label='调度密码']")
        pre_sched_user = sched_user_input.input_value()
        help_texts = dlg.locator(".cron-tip").all_inner_texts()
        print("A1 pre-filled scheduler user:", pre_sched_user, "help_texts:", help_texts)
        results["a1_prefilled_sched_user"] = pre_sched_user
        results["a1_sched_help"] = help_texts
        shot(page_a, "02-upgrade-sales-doris-dialog")

        # Anchor 2a: Empty scheduler username -> rejected
        sched_user_input.fill("")
        dlg.get_by_role("button", name="验证并保存").click()
        time.sleep(1.2)
        empty_msgs = toasts(page_a)
        print("A2 empty scheduler username -> toasts:", empty_msgs, "dialog_visible:", dlg.is_visible())
        results["a2_empty_rejected"] = {"toasts": empty_msgs, "dialog_still_open": dlg.is_visible()}
        shot(page_a, "03-a2-empty-scheduler-rejected")

        # Anchor 2b: Set odw_acc_sp_sales_sched + SalesSched_2026 -> save
        save_resps = capture(page_a, r"/v1/spaces/2/datasources")
        sched_user_input.fill("odw_acc_sp_sales_sched")
        sched_pw_input.fill("SalesSched_2026")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps:
                break
            page_a.wait_for_timeout(500)
        time.sleep(2.0)
        save_toasts = toasts(page_a)
        print("A2 save response:", save_resps, "toasts:", save_toasts)
        results["a2_save"] = {"responses": save_resps, "toasts": save_toasts}
        shot(page_a, "04-a2-after-save-sales-doris")

        # Check Dolphin datasources after save
        ds_list_dolphin = dolphin_datasources()
        print("A2 Dolphin datasources after save:", ds_list_dolphin)
        results["a2_dolphin_datasources"] = ds_list_dolphin

        # Also check alice's view of legacy tasks in /workflows?tab=tasks (Anchor 1 + Anchor 7 admin view)
        page_a.goto(BASE + "/workflows?tab=tasks")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        shot(page_a, "05-a1-legacy-tasks-list")
        # Open acc591_legacy_unbound edit drawer as alice
        unbound_row = page_a.locator(".el-table__row", has_text="acc591_legacy_unbound").first
        if unbound_row.count():
            unbound_row.get_by_role("button", name="编辑").click()
            time.sleep(1.5)
            legacy_hint = page_a.locator("[data-test=legacy-datasource-hint]").all_inner_texts()
            print("A1 unbound task legacy hint:", legacy_hint)
            results["a1_unbound_legacy_hint"] = legacy_hint
            shot(page_a, "06-a1-legacy-unbound-drawer")
            page_a.keyboard.press("Escape")
            time.sleep(0.8)
        # Open acc591_legacy_bound edit drawer as alice (admin unsynced warning!)
        bound_row = page_a.locator(".el-table__row", has_text="acc591_legacy_bound").first
        if bound_row.count():
            bound_row.get_by_role("button", name="编辑").click()
            time.sleep(1.5)
            admin_warn = page_a.locator("[data-test=datasource-unsynced-warning]").all_inner_texts()
            sched_hint = page_a.locator("[data-test=datasource-scheduler-hint]").all_inner_texts()
            print("A1/A7 bound task (alice admin): sched_hint=", sched_hint, "admin_warn=", admin_warn)
            results["a7_alice_admin_warn"] = admin_warn
            results["a3_alice_sched_hint"] = sched_hint
            shot(page_a, "07-a7-alice-admin-unsynced-warning")

        ctx_a.close()

        # --- ANCHOR 3 (UI), ANCHOR 4 (UI), ANCHOR 7 (Developer view): bob in 销售分析 ---
        ctx_b, page_b = login(b, "bob")
        page_b.goto(BASE + "/datastudio")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_b.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_b, "销售分析")
        page_b.goto(BASE + "/workflows?tab=tasks")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.5)

        # Click create task button
        create_btn = page_b.get_by_role("button", name=re.compile("新建任务|创建任务")).first
        create_btn.click()
        time.sleep(1.5)
        drawer = page_b.locator(".el-drawer:visible")

        # Verify SQL node is selected (or select SQL)
        ds_select = drawer.locator("[data-test=sql-space-datasource]")
        if ds_select.count() == 0:
            # select task type SQL
            drawer.locator(".el-form-item", has_text="任务类型").locator(".el-select").click()
            time.sleep(0.5)
            page_b.locator(".el-select-dropdown__item:visible", has_text="SQL").first.click()
            time.sleep(0.8)

        # Open the single datasource dropdown and list options
        ds_select.click()
        time.sleep(0.8)
        dropdown_opts = [t.strip() for t in page_b.locator(".el-select-dropdown__item:visible").all_inner_texts()]
        print("A3/A4 bob datasource dropdown options:", dropdown_opts)
        results["a3_a4_bob_dropdown_opts"] = dropdown_opts
        shot(page_b, "08-a3-a4-bob-datasource-dropdown")

        # Select sales_doris
        page_b.locator(".el-select-dropdown__item:visible", has_text="sales_doris").first.click()
        time.sleep(0.8)
        bob_sched_hint = drawer.locator("[data-test=datasource-scheduler-hint]").all_inner_texts()
        bob_unsynced_warn = drawer.locator("[data-test=datasource-unsynced-warning]").all_inner_texts()
        bob_has_admin_link = drawer.locator("[data-test=datasource-unsynced-warning] button").count()
        print("A3/A7 bob selected sales_doris: hint=", bob_sched_hint, "warn=", bob_unsynced_warn, "admin_link_count=", bob_has_admin_link)
        results["a3_bob_sched_hint"] = bob_sched_hint
        results["a7_bob_unsynced_warn"] = bob_unsynced_warn
        results["a7_bob_has_admin_link"] = bob_has_admin_link
        shot(page_b, "09-a7-bob-developer-unsynced-warning")

        # Fill task fields and save draft SQL task writing into odw_acc_sp_sales.orders
        drawer.get_by_placeholder("请输入任务名称").fill("acc591_sales_write")
        sql_ed = drawer.locator(".cm-content").first
        sql_ed.click()
        page_b.keyboard.insert_text("INSERT INTO odw_acc_sp_sales.orders (id, region_id, amount, dt, note, note2) VALUES (99591, 1, 12.34, '2026-12-17', CURRENT_USER(), 'acc591')")
        time.sleep(1.0)
        task_save_resps = capture(page_b, r"/v1/tasks")
        drawer.get_by_role("button", name=re.compile("保\\s*存|创\\s*建|确\\s*定")).last.click()
        for _ in range(20):
            if task_save_resps:
                break
            page_b.wait_for_timeout(500)
        time.sleep(1.5)
        print("A3 bob save draft SQL task:", task_save_resps, "toasts:", toasts(page_b))
        results["a3_bob_save_draft"] = task_save_resps
        shot(page_b, "10-a3-bob-saved-draft-task")

        ctx_b.close()
        b.close()

    # --- API CHECKS: Anchor 4 (cross-space forced spaceDatasourceId) & Anchor 6 (publish unsynced fails) ---
    bob_api = Api("bob")
    # 4a: bob tries to fetch space 3 (财务) datasource options -> should be 403
    st_opt3, r_opt3 = bob_api.call("GET", "/v1/spaces/3/datasources/options")
    print("A4 bob GET space 3 options:", st_opt3, r_opt3)
    results["a4_bob_space3_options"] = {"status": st_opt3, "resp": r_opt3}

    # 4b: bob tries to create SQL task in space 2 forcing fin_doris's spaceDatasourceId -> should be rejected
    st_force, r_force = bob_api.call("POST", "/v1/tasks", {
        "task": {
            "taskName": "acc591_cross_space_attempt",
            "taskCode": "acc591_cross_space_attempt",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "dolphinFlag": "YES",
            "spaceDatasourceId": fin_ds_id,
            "taskSql": "SELECT 1",
            "status": "draft",
        },
        "inputTableIds": [],
        "outputTableIds": [],
    }, headers={"X-Space-Id": "2"})
    print("A4 bob POST task forcing fin_doris id:", st_force, r_force)
    results["a4_api_force_fin_id_create"] = {"status": st_force, "resp": r_force}

    # 4c: bob tries to create SQL task in space 2 with missing spaceDatasourceId -> should be rejected
    st_missing, r_missing = bob_api.call("POST", "/v1/tasks", {
        "task": {
            "taskName": "acc591_no_ds_attempt",
            "taskCode": "acc591_no_ds_attempt",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "dolphinFlag": "YES",
            "taskSql": "SELECT 1",
            "status": "draft",
        },
        "inputTableIds": [],
        "outputTableIds": [],
    }, headers={"X-Space-Id": "2"})
    print("A3/A4 bob POST SQL task without spaceDatasourceId:", st_missing, r_missing)
    results["a3_api_missing_ds"] = {"status": st_missing, "resp": r_missing}

    # Find task id of acc591_sales_write, put it in a workflow, try to publish while sales_doris is FAILED (Anchor 6)
    st_list, r_list = bob_api.call("GET", "/v1/tasks?pageNum=1&pageSize=50", headers={"X-Space-Id": "2"})
    records = ((r_list.get("data") or {}).get("records")) or []
    sales_task_id = None
    for rec in records:
        if rec.get("taskName") == "acc591_sales_write":
            sales_task_id = rec.get("id")
            break
    print("sales_task_id:", sales_task_id)
    if sales_task_id:
        # Also test PUT forcing fin_doris id
        st_put_force, r_put_force = bob_api.call("PUT", f"/v1/tasks/{sales_task_id}", {
            "task": {
                "taskName": "acc591_sales_write",
                "taskCode": "acc591_sales_write",
                "taskType": "batch",
                "engine": "dolphin",
                "dolphinNodeType": "SQL",
                "dolphinFlag": "YES",
                "spaceDatasourceId": fin_ds_id,
                "taskSql": "SELECT 1",
                "status": "draft",
            },
            "inputTableIds": [],
            "outputTableIds": [],
        }, headers={"X-Space-Id": "2"})
        print("A4 bob PUT task forcing fin_doris id:", st_put_force, r_put_force)
        results["a4_api_force_fin_id_update"] = {"status": st_put_force, "resp": r_put_force}

        # Create workflow and try publish while unsynced
        st_wf, r_wf = bob_api.call("POST", "/v1/workflows", {
            "workflowName": "acc591_sales_wf",
            "tasks": [{"taskId": sales_task_id, "entry": True, "exit": True}],
        }, headers={"X-Space-Id": "2"})
        print("Create workflow:", st_wf, r_wf)
        wf_id = (r_wf.get("data") or {}).get("id")
        results["wf_create"] = {"status": st_wf, "resp": r_wf}
        if wf_id:
            st_prev, r_prev = bob_api.call("POST", f"/v1/workflows/{wf_id}/publish/preview", {"operation": "deploy"}, headers={"X-Space-Id": "2"})
            print("A6 publish preview while unsynced:", st_prev, r_prev)
            st_pub, r_pub = bob_api.call("POST", f"/v1/workflows/{wf_id}/publish", {"operation": "deploy", "confirmDiff": True}, headers={"X-Space-Id": "2"})
            print("A6 publish deploy while unsynced:", st_pub, r_pub)
            results["a6_publish_preview_unsynced"] = {"status": st_prev, "resp": r_prev}
            results["a6_publish_deploy_unsynced"] = {"status": st_pub, "resp": r_pub}

    with open(os.path.join(SHOTS, "part1-results.json"), "w") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("DONE PART 1")

if __name__ == "__main__":
    run()
