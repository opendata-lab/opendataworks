import json, os, re, subprocess, sys, time, urllib.parse, urllib.request, http.cookiejar
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, API, PW, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591")
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()
MYSQL_JAR = "/Users/miliguo/.m2/repository/com/mysql/mysql-connector-j/8.0.33/mysql-connector-j-8.0.33.jar"

def shot(page, name):
    p = os.path.join(SHOTS, name + ".png")
    page.screenshot(path=p, full_page=True)
    print(f"[SHOT] {p}")

def dsql(sql):
    r = subprocess.run(
        ["/private/tmp/claude-501/-Users-miliguo-project-opendataworks/9db4bee2-c5aa-447f-928a-7377a8edfc74/scratchpad/dsql", sql],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True
    )
    return r.stdout.strip()

def mysql_exec(sql):
    return subprocess.check_output(
        ["docker", "exec", "odw-acc-sp-mysql", "mysql", "--default-character-set=utf8mb4", "-uroot", "-pAccRoot_2026", "opendataworks", "-e", sql],
        stderr=subprocess.STDOUT, text=True
    )

def dolphin_get(path):
    req = urllib.request.Request(
        f"http://127.0.0.1:18312/dolphinscheduler{path}",
        headers={"token": DOLPHIN_TOKEN},
    )
    with urllib.request.urlopen(req, timeout=15) as r:
        return json.loads(r.read())

def wait_dolphin_up(timeout=90):
    t0 = time.time()
    while time.time() - t0 < timeout:
        try:
            req = urllib.request.Request("http://127.0.0.1:18312/dolphinscheduler/actuator/health")
            with urllib.request.urlopen(req, timeout=3) as r:
                if r.status == 200:
                    print(f"Dolphin UP in {time.time()-t0:.1f}s")
                    return True
        except Exception:
            time.sleep(2)
    return False

def recreate_dolphin_token_and_project():
    # Login to Dolphin to get sessionId, then create token with exact DOLPHIN_TOKEN and recreate space 2 project
    jar = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    data = urllib.parse.urlencode({"userName": "admin", "userPassword": "dolphinscheduler123"}).encode()
    req = urllib.request.Request("http://127.0.0.1:18312/dolphinscheduler/login", data=data, method="POST")
    with op.open(req, timeout=15) as r:
        login_res = json.loads(r.read())
    print("Dolphin login:", login_res)
    session_id = (login_res.get("data") or {}).get("sessionId")

    # Create access token with the exact existing value
    t_data = urllib.parse.urlencode({
        "userId": "1",
        "expireTime": "2030-12-31 23:59:59",
        "token": DOLPHIN_TOKEN,
    }).encode()
    req2 = urllib.request.Request(
        "http://127.0.0.1:18312/dolphinscheduler/access-tokens",
        data=t_data, method="POST",
        headers={"sessionId": session_id or ""},
    )
    with op.open(req2, timeout=15) as r:
        tok_res = json.loads(r.read())
    print("Dolphin recreate token:", tok_res)

    # Create project for space 2 and update portal space.project_code + data_workflow.project_code
    p_data = urllib.parse.urlencode({
        "projectName": "odw_d47baa914fb741aa8d283058491f37cd",
        "description": "OpenDataWorks acc591 recreated after Dolphin H2 restart",
    }).encode()
    req3 = urllib.request.Request(
        "http://127.0.0.1:18312/dolphinscheduler/projects",
        data=p_data, method="POST",
        headers={"token": DOLPHIN_TOKEN},
    )
    with urllib.request.urlopen(req3, timeout=15) as r:
        proj_res = json.loads(r.read())
    print("Dolphin recreate project:", proj_res)
    new_code = (proj_res.get("data") or {}).get("code")
    if new_code:
        mysql_exec(f"UPDATE space SET project_code = {new_code} WHERE id = 2; UPDATE data_workflow SET project_code = {new_code}, workflow_code = NULL, status = 'draft', publish_status = 'never' WHERE space_id = 2; UPDATE space_datasource SET dolphin_datasource_id = NULL WHERE space_id = 2;")
    return new_code

def poll_instance(proj_code, min_inst_id=0, timeout=60):
    t0 = time.time()
    while time.time() - t0 < timeout:
        time.sleep(2)
        insts = dolphin_get(f"/projects/{proj_code}/process-instances?pageNo=1&pageSize=10")
        tl = (insts.get("data") or {}).get("totalList") or []
        fresh = [x for x in tl if x.get("id", 0) > min_inst_id]
        if fresh:
            inst = fresh[0]
            st = inst.get("state")
            print(f"  poll inst id={inst.get('id')} state={st}")
            if st in ("SUCCESS", "FAILURE", "STOP"):
                tlist = dolphin_get(f"/projects/{proj_code}/process-instances/{inst['id']}/tasks")
                titems = (tlist.get("data") or {}).get("taskList") or []
                log_msg = ""
                if titems:
                    tlog = dolphin_get(f"/log/detail?taskInstanceId={titems[0]['id']}&skipLineNum=0&limit=300")
                    log_msg = (tlog.get("data") or {}).get("message") or ""
                return inst, log_msg
    return None, ""

def run():
    results = {}

    # === PART A: Anchor 6 with Dolphin STOPPED (unmodified database_name = NULL) ===
    mysql_exec("UPDATE doris_cluster SET database_name = NULL WHERE id = 2;")
    print("=== STOPPING DOLPHIN CONTAINER ===")
    subprocess.run(["docker", "stop", "odw-acc-sp-dolphin"], check=True)
    time.sleep(2)

    bob_api = Api("bob")

    with sync_playwright() as p:
        b = p.chromium.launch()
        ctx_a, page_a = login(b, "alice")
        page_a.goto(BASE + "/datastudio")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_a, "销售分析")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)

        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        save_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        t_down = toasts(page_a)
        unsynced_tags = page_a.locator("[data-testid=dolphin-unsynced-tag]").all_inner_texts()
        print("A6 save while Dolphin stopped:", save_resps, "toasts:", t_down, "tags:", unsynced_tags)
        results["a6_save_stopped"] = {"responses": save_resps, "toasts": t_down, "tags": unsynced_tags}
        shot(page_a, "30-a6-dolphin-stopped-saved")

        # Publish workflow while Dolphin stopped -> expect exact error message
        st_pub_down, r_pub_down = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        print("A6 publish while Dolphin stopped:", st_pub_down, r_pub_down)
        results["a6_publish_stopped"] = {"status": st_pub_down, "resp": r_pub_down}

        # === PART B: Add mysql-connector-j to Dolphin, start Dolphin, recreate token & project ===
        print("=== COPYING mysql-connector-j-8.0.33.jar INTO DOLPHIN & STARTING ===")
        for sub in ("standalone-server", "worker-server", "api-server"):
            subprocess.run(["docker", "cp", MYSQL_JAR, f"odw-acc-sp-dolphin:/opt/dolphinscheduler/libs/{sub}/"], check=True)
        subprocess.run(["docker", "start", "odw-acc-sp-dolphin"], check=True)
        assert wait_dolphin_up(90), "Dolphin did not start in 90s"
        time.sleep(3)
        proj_code = recreate_dolphin_token_and_project()
        results["recreated_proj_code"] = proj_code

        # Verify unmodified re-save STILL fails with 10033 when database_name is NULL
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        save_resps_null = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps_null:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("A6 re-save after start (unmodified database_name=NULL):", save_resps_null)
        results["a6_resave_unmodified_after_start"] = save_resps_null

        # === PART C: Live Execution Diagnostic Probe with database_name = 'information_schema' ===
        print("=== DIAGNOSTIC PROBE: Setting doris_cluster.database_name='information_schema' ===")
        mysql_exec("UPDATE doris_cluster SET database_name = 'information_schema' WHERE id = 2;")

        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        save_resps_ok = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps_ok:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("PROBE A6 recovered with information_schema:", save_resps_ok, "toasts:", toasts(page_a))
        results["probe_a6_recovered"] = {"responses": save_resps_ok, "toasts": toasts(page_a)}
        shot(page_a, "31-probe-a6-recovered-synced")

        ds_list1 = dolphin_get("/datasources?pageNo=1&pageSize=50")
        print("PROBE Dolphin datasources (information_schema):", json.dumps(ds_list1, ensure_ascii=False))
        results["probe_dolphin_ds_info_schema"] = ds_list1
        ds_id1 = ((ds_list1.get("data") or {}).get("totalList") or [{}])[0].get("id")

        # Update task 5 SQL so CURRENT_USER() fits cleanly in orders.note (varchar 20) + note2 (varchar 20) and retryTimes=0
        st_upd, r_upd = bob_api.call("PUT", "/v1/tasks/5?spaceId=2", {
            "spaceId": 2,
            "task": {
                "taskName": "acc591_sales_write",
                "taskType": "batch",
                "engine": "dolphin",
                "dolphinNodeType": "SQL",
                "dolphinFlag": "YES",
                "spaceDatasourceId": 2,
                "retryTimes": 0,
                "taskSql": "INSERT INTO odw_acc_sp_sales.orders (id, region_id, amount, dt, note, note2) VALUES (99591, 1, 12.34, '2026-12-17', SUBSTR(CURRENT_USER(), 18, 20), SUBSTR(CURRENT_USER(), 38, 20))",
                "status": "draft",
            },
            "inputTableIds": [],
            "outputTableIds": [6],
        })
        print("Update task 5 SQL:", st_upd, r_upd)

        # Deploy, online, and execute workflow 1
        st_d1, r_d1 = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        st_o1, r_o1 = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
        print("PROBE A3 deploy/online:", st_d1, r_d1, st_o1, r_o1)
        st_e1, r_e1 = bob_api.call("POST", "/v1/workflows/1/execute?spaceId=2", {})
        print("PROBE A3 execute 1:", st_e1, r_e1)
        inst1, log1 = poll_instance(proj_code, min_inst_id=0, timeout=60)
        print("PROBE A3 inst1 state:", inst1.get("state") if inst1 else None)
        print("PROBE A3 inst1 log tail:\n", log1[-1000:])
        rows1 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
        print("PROBE A3 Doris rows after run 1:\n", rows1)
        results["probe_a3_live"] = {
            "state": inst1.get("state") if inst1 else None,
            "inst_id": inst1.get("id") if inst1 else None,
            "doris_rows": rows1,
            "log_tail": log1[-1500:],
        }

        # === PART D: Anchor 4 live Doris permission denial (task using sales_doris writing odw_acc_sp_fin.ledger) ===
        st_ft, r_ft = bob_api.call("POST", "/v1/tasks?spaceId=2", {
            "spaceId": 2,
            "task": {
                "taskName": "acc591_fin_write_denied",
                "taskCode": "acc591_fin_write_denied",
                "taskType": "batch",
                "engine": "dolphin",
                "dolphinNodeType": "SQL",
                "dolphinFlag": "YES",
                "spaceDatasourceId": 2,
                "retryTimes": 0,
                "taskSql": "INSERT INTO odw_acc_sp_fin.ledger (id, account, amount) VALUES (99591, 'denied', 1.00)",
                "status": "draft",
            },
            "inputTableIds": [],
            "outputTableIds": [],
        })
        fin_task_id = (r_ft.get("data") or {}).get("id")
        print("PROBE A4 create fin-write task:", st_ft, fin_task_id)
        st_fw, r_fw = bob_api.call("POST", "/v1/workflows?spaceId=2", {
            "spaceId": 2,
            "workflowName": "acc591_fin_denied_wf",
            "tasks": [{"taskId": fin_task_id, "entry": True, "exit": True}],
        })
        fin_wf_id = (r_fw.get("data") or {}).get("id")
        bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
        min_id = inst1["id"] if inst1 else 0
        st_fe, r_fe = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/execute?spaceId=2", {})
        print("PROBE A4 execute fin-write wf:", st_fe, r_fe)
        inst2, log2 = poll_instance(proj_code, min_inst_id=min_id, timeout=60)
        print("PROBE A4 inst2 state:", inst2.get("state") if inst2 else None)
        print("PROBE A4 inst2 log tail:\n", log2[-1200:])
        fin_rows = dsql("SELECT * FROM odw_acc_sp_fin.ledger WHERE id = 99591;")
        print("PROBE A4 Doris fin.ledger row 99591:", repr(fin_rows))
        results["probe_a4_live_denied"] = {
            "state": inst2.get("state") if inst2 else None,
            "inst_id": inst2.get("id") if inst2 else None,
            "fin_rows": fin_rows,
            "log_tail": log2[-1500:],
        }

        # === PART E: Anchor 5 live password rotation + re-run wf 1 WITHOUT republishing ===
        print("=== PROBE A5: Rotating password to SalesSched_2026_v3 and re-running wf 1 WITHOUT republishing ===")
        dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v3');")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        dlg.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v3")
        save_resps_v3 = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps_v3:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("PROBE A5 save v3 password:", save_resps_v3, "toasts:", toasts(page_a))
        ds_list2 = dolphin_get("/datasources?pageNo=1&pageSize=50")
        ds_id2 = ((ds_list2.get("data") or {}).get("totalList") or [{}])[0].get("id")
        print(f"PROBE A5 Dolphin datasource id before={ds_id1}, after={ds_id2}, same={ds_id1 == ds_id2}")

        # Re-run wf 1 WITHOUT republishing!
        min_id2 = inst2["id"] if inst2 else min_id
        st_e3, r_e3 = bob_api.call("POST", "/v1/workflows/1/execute?spaceId=2", {})
        print("PROBE A5 execute wf 1 without republish:", st_e3, r_e3)
        inst3, log3 = poll_instance(proj_code, min_inst_id=min_id2, timeout=60)
        print("PROBE A5 inst3 state:", inst3.get("state") if inst3 else None)
        rows3 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
        print("PROBE A5 Doris rows after run 2 (expect 2 rows):\n", rows3)
        results["probe_a5_live_rerun"] = {
            "ds_id_before": ds_id1,
            "ds_id_after": ds_id2,
            "same_id": ds_id1 == ds_id2,
            "state": inst3.get("state") if inst3 else None,
            "inst_id": inst3.get("id") if inst3 else None,
            "doris_rows": rows3,
        }

        # Take a screenshot of Dolphin UI or portal workflow detail showing the execution
        page_a.goto(BASE + "/workflows/1")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        shot(page_a, "32-probe-a5-workflow-after-rerun")

        ctx_a.close()
        b.close()

    with open(os.path.join(SHOTS, "part4-results.json"), "w") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("DONE PART 4")

if __name__ == "__main__":
    run()
