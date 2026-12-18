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

def wait_dolphin_up(timeout=90):
    t0 = time.time()
    while time.time() - t0 < timeout:
        try:
            req = urllib.request.Request(
                "http://127.0.0.1:18312/dolphinscheduler/datasources?pageNo=1&pageSize=10",
                headers={"token": DOLPHIN_TOKEN},
            )
            with urllib.request.urlopen(req, timeout=3) as r:
                if r.status == 200:
                    print(f"Dolphin UP in {time.time()-t0:.1f}s")
                    return True
        except Exception:
            time.sleep(2)
    return False

def run():
    results = {}
    bob_api = Api("bob")
    fin_ds_id = 4
    sales_task_id = 5

    # 1. Anchor 4 API checks (with spaceId=2)
    st_f1, r_f1 = bob_api.call("POST", "/v1/tasks?spaceId=2", {
        "spaceId": 2,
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
    })
    print("A4 POST task forcing fin_doris id (4):", st_f1, r_f1)
    results["a4_post_force_fin"] = {"status": st_f1, "resp": r_f1}

    st_f2, r_f2 = bob_api.call("PUT", f"/v1/tasks/{sales_task_id}?spaceId=2", {
        "spaceId": 2,
        "task": {
            "taskName": "acc591_sales_write",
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
    })
    print("A4 PUT task forcing fin_doris id (4):", st_f2, r_f2)
    results["a4_put_force_fin"] = {"status": st_f2, "resp": r_f2}

    st_m, r_m = bob_api.call("POST", "/v1/tasks?spaceId=2", {
        "spaceId": 2,
        "task": {
            "taskName": "acc591_missing_ds_attempt",
            "taskCode": "acc591_missing_ds_attempt",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "dolphinFlag": "YES",
            "taskSql": "SELECT 1",
            "status": "draft",
        },
        "inputTableIds": [],
        "outputTableIds": [],
    })
    print("A3 POST SQL task missing spaceDatasourceId:", st_m, r_m)
    results["a3_post_missing_ds"] = {"status": st_m, "resp": r_m}

    # 2. Create workflow acc591_sales_wf containing task 5 and check publish preview/deploy while unsynced
    st_wf, r_wf = bob_api.call("POST", "/v1/workflows?spaceId=2", {
        "spaceId": 2,
        "workflowName": "acc591_sales_wf",
        "tasks": [{"taskId": sales_task_id, "entry": True, "exit": True}],
    })
    print("Create workflow:", st_wf, r_wf)
    wf_id = (r_wf.get("data") or {}).get("id")
    results["wf_create"] = {"status": st_wf, "resp": r_wf}

    if wf_id:
        st_prev, r_prev = bob_api.call("POST", f"/v1/workflows/{wf_id}/publish/preview?spaceId=2", {"operation": "deploy"})
        print("A6 publish preview while unsynced:", st_prev, r_prev)
        st_pub, r_pub = bob_api.call("POST", f"/v1/workflows/{wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        print("A6 publish deploy while unsynced:", st_pub, r_pub)
        results["a6_preview_unsynced"] = {"status": st_prev, "resp": r_prev}
        results["a6_deploy_unsynced"] = {"status": st_pub, "resp": r_pub}

    # 3. Check DataStudio "存为任务" pre-selection as bob
    with sync_playwright() as p:
        b = p.chromium.launch()
        ctx_b, page_b = login(b, "bob")
        page_b.goto(BASE + "/datastudio")
        page_b.wait_for_load_state("networkidle")
        time.sleep(2.0)
        if "销售分析" not in page_b.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_b, "销售分析")
        if page_b.locator(".cm-content").count() == 0:
            page_b.get_by_role("button", name=re.compile("新建 SQL 查询")).click()
            time.sleep(1.5)
        ed = page_b.locator(".cm-content").first
        ed.click()
        page_b.keyboard.insert_text("SELECT 1")
        time.sleep(0.5)
        save_task_btn = page_b.get_by_role("button", name="存为任务")
        if save_task_btn.count():
            save_task_btn.first.click()
            time.sleep(1.5)
            drawer = page_b.locator(".el-drawer:visible")
            ds_val = drawer.locator("[data-test=sql-space-datasource]").inner_text() if drawer.locator("[data-test=sql-space-datasource]").count() else ""
            warn_val = drawer.locator("[data-test=datasource-unsynced-warning]").all_inner_texts()
            print("DataStudio 存为任务 preselected:", repr(ds_val), "warn:", warn_val)
            results["studio_save_as_task"] = {"ds_text": ds_val, "warn": warn_val}
            shot(page_b, "11-studio-save-as-task-bob")
        ctx_b.close()

        # 4. Also test UI publish of acc591_sales_wf while sales_doris is unsynced (as bob and as alice)
        if wf_id:
            ctx_a, page_a = login(b, "alice")
            page_a.goto(BASE + "/datastudio")
            page_a.wait_for_load_state("networkidle")
            time.sleep(1.5)
            if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
                switch_space(page_a, "销售分析")
            page_a.goto(BASE + f"/workflows/{wf_id}")
            page_a.wait_for_load_state("networkidle")
            time.sleep(1.5)
            pub_resps = capture(page_a, r"/publish")
            pub_btn = page_a.get_by_role("button", name=re.compile("发\\s*布")).first
            if pub_btn.count():
                pub_btn.click()
                time.sleep(2.5)
                shot(page_a, "12-a6-ui-publish-unsynced-error")
                print("A6 UI publish click while unsynced -> resps:", pub_resps, "toasts:", toasts(page_a), "dialogs:", page_a.locator(".el-alert, .el-message-box, .el-dialog:visible").all_inner_texts()[:3])
                results["a6_ui_publish_unsynced"] = {
                    "resps": pub_resps,
                    "toasts": toasts(page_a),
                    "dialogs": page_a.locator(".el-alert, .el-message-box, .el-dialog:visible").all_inner_texts()[:3],
                }
            ctx_a.close()
        b.close()

    with open(os.path.join(SHOTS, "part2-results.json"), "w") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print("DONE PART 2A")

if __name__ == "__main__":
    run()
