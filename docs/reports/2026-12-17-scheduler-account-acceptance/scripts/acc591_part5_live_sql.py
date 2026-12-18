import json, os, subprocess, sys, time, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591")
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()

def dsql(sql):
    r = subprocess.run(
        ["/private/tmp/claude-501/-Users-miliguo-project-opendataworks/9db4bee2-c5aa-447f-928a-7377a8edfc74/scratchpad/dsql", sql],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True
    )
    return r.stdout.strip()

def dolphin_get(path):
    req = urllib.request.Request(
        f"http://127.0.0.1:18312/dolphinscheduler{path}",
        headers={"token": DOLPHIN_TOKEN},
    )
    with urllib.request.urlopen(req, timeout=15) as r:
        return json.loads(r.read())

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
    proj_code = 192593640302368
    bob_api = Api("bob")

    # Verify Dolphin datasource
    ds1 = dolphin_get("/datasources?pageNo=1&pageSize=50")
    print("DOLPHIN DS:", json.dumps(ds1, ensure_ascii=False))
    ds_id1 = ((ds1.get("data") or {}).get("totalList") or [{}])[0].get("id")
    results["dolphin_ds_initial"] = ds1

    # 1. Anchor 3 live: deploy, online, execute wf 1 (writes SUBSTR(CURRENT_USER()) into odw_acc_sp_sales.orders)
    st_d, r_d = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
    st_o, r_o = bob_api.call("POST", "/v1/workflows/1/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
    print("A3 deploy:", st_d, r_d)
    print("A3 online:", st_o, r_o)
    st_e, r_e = bob_api.call("POST", "/v1/workflows/1/execute?spaceId=2", {})
    print("A3 execute:", st_e, r_e)
    inst1, log1 = poll_instance(proj_code, min_inst_id=0, timeout=60)
    print("A3 inst1 state:", inst1.get("state") if inst1 else None)
    rows1 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    print("A3 Doris rows after run 1:\n", rows1)
    if not rows1:
        print("A3 log tail:\n", log1[-1500:])
    results["a3_live"] = {
        "deploy": r_d, "online": r_o,
        "inst_id": inst1.get("id") if inst1 else None,
        "state": inst1.get("state") if inst1 else None,
        "doris_rows": rows1,
        "log_tail": log1[-1500:],
    }

    # 2. Anchor 4 live: task in 销售分析 using sales_doris writing into odw_acc_sp_fin.ledger -> Doris permission error in Dolphin!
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
    print("A4 create fin-write task:", st_ft, r_ft)
    fin_task_id = (r_ft.get("data") or {}).get("id")
    min_id = inst1["id"] if inst1 else 0
    if fin_task_id:
        st_fw, r_fw = bob_api.call("POST", "/v1/workflows?spaceId=2", {
            "spaceId": 2,
            "workflowName": "acc591_fin_denied_wf",
            "tasks": [{"taskId": fin_task_id, "entry": True, "exit": True}],
        })
        fin_wf_id = (r_fw.get("data") or {}).get("id")
        print("A4 create fin-write wf:", st_fw, fin_wf_id)
        d2 = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        o2 = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
        print("A4 deploy/online:", d2[0], o2[0])
        e2 = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/execute?spaceId=2", {})
        print("A4 execute:", e2)
        inst2, log2 = poll_instance(proj_code, min_inst_id=min_id, timeout=60)
        print("A4 inst2 state:", inst2.get("state") if inst2 else None)
        print("A4 log tail:\n", log2[-1500:])
        fin_rows = dsql("SELECT * FROM odw_acc_sp_fin.ledger WHERE id = 99591;")
        print("A4 Doris fin.ledger row 99591:", repr(fin_rows))
        results["a4_live_denied"] = {
            "inst_id": inst2.get("id") if inst2 else None,
            "state": inst2.get("state") if inst2 else None,
            "fin_rows": fin_rows,
            "log_tail": log2[-1500:],
        }
        if inst2:
            min_id = inst2["id"]
    else:
        results["a4_create_task_failed"] = {"status": st_ft, "resp": r_ft}

    # 3. Anchor 5 live: rotate odw_acc_sp_sales_sched password to SalesSched_2026_v4 in Doris & portal UI -> same Dolphin datasource id updated -> re-run wf 1 WITHOUT republishing -> SUCCESS!
    print("=== A5: Rotating password to SalesSched_2026_v4 ===")
    dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v4');")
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
        dlg.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v4")
        save_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(20):
            if save_resps:
                break
            page_a.wait_for_timeout(500)
        time.sleep(1.5)
        print("A5 UI save v4:", save_resps, "toasts:", toasts(page_a))
        page_a.screenshot(path=os.path.join(SHOTS, "33-probe-a5-rotated-v4.png"), full_page=True)
        ctx_a.close()
        b.close()

    ds2 = dolphin_get("/datasources?pageNo=1&pageSize=50")
    ds_id2 = ((ds2.get("data") or {}).get("totalList") or [{}])[0].get("id")
    print(f"A5 Dolphin datasource id before={ds_id1}, after={ds_id2}, same={ds_id1 == ds_id2}")

    # Re-run wf 1 WITHOUT republishing!
    st_e3, r_e3 = bob_api.call("POST", "/v1/workflows/1/execute?spaceId=2", {})
    print("A5 execute wf 1 WITHOUT republishing:", st_e3, r_e3)
    inst3, log3 = poll_instance(proj_code, min_inst_id=min_id, timeout=60)
    print("A5 inst3 state:", inst3.get("state") if inst3 else None)
    rows3 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    print("A5 Doris rows after run 2 (expect 2 rows):\n", rows3)
    results["a5_live"] = {
        "ds_id_before": ds_id1,
        "ds_id_after": ds_id2,
        "same_id": ds_id1 == ds_id2,
        "inst_id": inst3.get("id") if inst3 else None,
        "state": inst3.get("state") if inst3 else None,
        "doris_rows": rows3,
        "log_tail": log3[-1200:] if (inst3 and inst3.get("state") != "SUCCESS") else "SUCCESS",
    }

    with open(os.path.join(SHOTS, "part5-live-results.json"), "w") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("DONE PART 5")

if __name__ == "__main__":
    run()
