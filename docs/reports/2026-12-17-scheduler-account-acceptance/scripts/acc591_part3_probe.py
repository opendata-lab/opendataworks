import json, os, re, subprocess, sys, time, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, API, PW, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591")
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()

def shot(page, name):
    p = os.path.join(SHOTS, name + ".png")
    page.screenshot(path=p, full_page=True)
    print(f"[SHOT] {p}")

def dsql(sql):
    out = subprocess.check_output(
        ["/private/tmp/claude-501/-Users-miliguo-project-opendataworks/9db4bee2-c5aa-447f-928a-7377a8edfc74/scratchpad/dsql", sql],
        stderr=subprocess.STDOUT, text=True
    )
    return out.strip()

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

def run():
    results = {}

    # Diagnostic workaround for Bug #1 ONLY (DB data tweak, no product code change):
    print("=== DIAGNOSTIC PROBE: Setting doris_cluster.database_name='odw_acc_sp_sales' for id=2 ===")
    mysql_exec("UPDATE doris_cluster SET database_name = 'odw_acc_sp_sales' WHERE id = 2;")

    with sync_playwright() as p:
        b = p.chromium.launch()

        # 1. Re-save sales_doris as alice via UI -> see if Dolphin sync succeeds!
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
        print("PROBE A2 re-save sales_doris:", save_resps, "toasts:", toasts(page_a))
        results["probe_a2_save"] = {"responses": save_resps, "toasts": toasts(page_a)}
        shot(page_a, "20-probe-a2-sales-doris-synced")

        ds_dolphin = dolphin_get("/datasources?pageNo=1&pageSize=50")
        print("PROBE A2 Dolphin datasources:", json.dumps(ds_dolphin, ensure_ascii=False))
        results["probe_a2_dolphin_ds"] = ds_dolphin
        ds_items = (ds_dolphin.get("data") or {}).get("totalList") or []
        ds_id_before_pw = ds_items[0]["id"] if ds_items else None

        # 2. Check DataStudio 存为任务 WITH connection selected as bob
        ctx_b, page_b = login(b, "bob")
        page_b.goto(BASE + "/datastudio")
        page_b.wait_for_load_state("networkidle")
        time.sleep(2.0)
        if "销售分析" not in page_b.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_b, "销售分析")
        if page_b.locator(".cm-content").count() == 0:
            page_b.get_by_role("button", name=re.compile("新建 SQL 查询")).click()
            time.sleep(1.5)
        conn = page_b.locator(".el-select", has_text="选择连接")
        if conn.count():
            conn.first.click()
            time.sleep(0.5)
            page_b.locator(".el-select-dropdown__item:visible", has_text="sales_doris").first.click()
            time.sleep(0.5)
        ed = page_b.locator(".cm-content").first
        ed.click()
        page_b.keyboard.insert_text("SELECT 1")
        time.sleep(0.5)
        page_b.get_by_role("button", name="存为任务").first.click()
        time.sleep(1.5)
        drawer = page_b.locator(".el-drawer:visible")
        ds_val = drawer.locator("[data-test=sql-space-datasource]").inner_text() if drawer.locator("[data-test=sql-space-datasource]").count() else ""
        print("PROBE DataStudio 存为任务 with sales_doris selected -> preselected:", repr(ds_val))
        results["probe_studio_save_as_task"] = ds_val
        shot(page_b, "21-probe-studio-save-as-task-preselected")
        ctx_b.close()

        # 3. Publish & run acc591_sales_wf (wf_id=1) as bob
        bob_api = Api("bob")
        st_dep, r_dep = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        print("PROBE A3 deploy wf 1:", st_dep, r_dep)
        results["probe_a3_deploy"] = {"status": st_dep, "resp": r_dep}

        st_on, r_on = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
        print("PROBE A3 online wf 1:", st_on, r_on)
        results["probe_a3_online"] = {"status": st_on, "resp": r_on}

        # Inspect Dolphin process definition for space 2 project (192590019986208)
        defs = dolphin_get("/projects/192590019986208/process-definition?pageNo=1&pageSize=20")
        print("PROBE A3 Dolphin process definitions:", json.dumps(defs, ensure_ascii=False)[:1000])
        results["probe_a3_dolphin_defs"] = defs

        # Execute workflow 1 via portal API
        st_exec, r_exec = bob_api.call("POST", "/v1/workflows/1/execute?spaceId=2", {})
        print("PROBE A3 execute wf 1:", st_exec, r_exec)
        results["probe_a3_execute"] = {"status": st_exec, "resp": r_exec}

        # Poll Dolphin process instances for 20s
        inst_state = None
        inst_detail = None
        for i in range(15):
            time.sleep(2)
            insts = dolphin_get("/projects/192590019986208/process-instances?pageNo=1&pageSize=10")
            tl = (insts.get("data") or {}).get("totalList") or []
            if tl:
                inst_detail = tl[0]
                inst_state = inst_detail.get("state")
                print(f"  poll {i}: inst id={inst_detail.get('id')} state={inst_state}")
                if inst_state in ("SUCCESS", "FAILURE", "STOP"):
                    break
        results["probe_a3_inst"] = inst_detail

        # Fetch task instance log from Dolphin
        if inst_detail:
            tlist = dolphin_get(f"/projects/192590019986208/process-instances/{inst_detail['id']}/tasks")
            titems = (tlist.get("data") or {}).get("taskList") or []
            if titems:
                tid = titems[0]["id"]
                tlog = dolphin_get(f"/log/detail?taskInstanceId={tid}&skipLineNum=0&limit=200")
                print("PROBE A3 Dolphin task log:\n", ((tlog.get("data") or {}).get("message") or "")[:1500])
                results["probe_a3_task_log"] = (tlog.get("data") or {}).get("message")

        # Check Doris orders table for row 99591
        doris_rows = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
        print("PROBE A3 Doris row 99591:", doris_rows)
        results["probe_a3_doris_rows"] = doris_rows

        # 4. Anchor 5 probe: change scheduler password in Doris + portal UI -> verify SAME Dolphin datasource id updated!
        print("=== PROBE A5: Rotating odw_acc_sp_sales_sched password ===")
        dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v2');")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        dlg.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v2")
        save_resps5 = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps5:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("PROBE A5 save new password:", save_resps5, "toasts:", toasts(page_a))
        results["probe_a5_save"] = {"responses": save_resps5, "toasts": toasts(page_a)}
        shot(page_a, "22-probe-a5-password-rotated")

        ds_dolphin_after = dolphin_get("/datasources?pageNo=1&pageSize=50")
        print("PROBE A5 Dolphin datasources after password change:", json.dumps(ds_dolphin_after, ensure_ascii=False))
        results["probe_a5_dolphin_ds_after"] = ds_dolphin_after
        ds_items_after = (ds_dolphin_after.get("data") or {}).get("totalList") or []
        ds_id_after_pw = ds_items_after[0]["id"] if ds_items_after else None
        print(f"PROBE A5 id before={ds_id_before_pw}, id after={ds_id_after_pw}, same={ds_id_before_pw == ds_id_after_pw}")
        results["probe_a5_same_id"] = {"before": ds_id_before_pw, "after": ds_id_after_pw}

        ctx_a.close()
        b.close()

    with open(os.path.join(SHOTS, "part3-probe-results.json"), "w") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("DONE PART 3 PROBE")

if __name__ == "__main__":
    run()
