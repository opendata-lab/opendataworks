import json, os, re, subprocess, sys, time, urllib.error, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, API, PW, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591-reverify")
os.makedirs(SHOTS, exist_ok=True)
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()
MCP_TOKEN = open("/Users/miliguo/project/odw-acc-space/mcp-token").read().strip()
MCP_URL = "http://127.0.0.1:18382/api/mcp/"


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


def poll_instance(proj_code, min_inst_id=0, timeout=75):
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


def mcp_call(name, args, user="bob"):
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}
    h = {
        "Authorization": "Bearer " + MCP_TOKEN,
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "X-Agent-User-Id": user,
    }
    req = urllib.request.Request(MCP_URL, data=json.dumps(body).encode(), headers=h, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            raw = r.read().decode()
            code = r.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        code = e.code
    if raw.startswith("event:") or "data:" in raw[:20]:
        raw = "".join(l[5:] for l in raw.splitlines() if l.startswith("data:"))
    j = json.loads(raw)
    res = j.get("result") or j
    text = res.get("content", [{}])[0].get("text", "") if isinstance(res, dict) and "content" in res else json.dumps(j, ensure_ascii=False)
    return code, (res.get("isError") if isinstance(res, dict) else None), text


def run():
    results = {}
    # Clean draft workflows from failed first attempt
    mysql_exec("DELETE FROM workflow_task_relation WHERE workflow_id IN (1, 2); DELETE FROM workflow_version WHERE workflow_id IN (1, 2); DELETE FROM data_workflow WHERE id IN (1, 2);")
    dsql("DELETE FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    dsql("DELETE FROM odw_acc_sp_fin.ledger WHERE id = 99591;")

    proj_code = int(mysql_exec("SELECT project_code FROM space WHERE id = 2;").strip().splitlines()[-1].strip())
    orders_tid = int(mysql_exec("SELECT id FROM data_table WHERE db_name='odw_acc_sp_sales' AND table_name='orders' AND deleted=0 LIMIT 1;").strip().splitlines()[-1].strip())
    print(f"Space 2 project_code={proj_code}, orders_tid={orders_tid}")

    sql_text = (
        "INSERT INTO odw_acc_sp_sales.orders (id, region_id, amount, dt, note, note2) "
        "VALUES (99591, 1, 88.50, '2026-12-17', SUBSTR(CURRENT_USER(), 18, 20), SUBSTR(CURRENT_USER(), 38, 20))"
    )

    with sync_playwright() as p:
        b = p.chromium.launch()
        # === ANCHOR 3 UI: bob creates SQL task via UI ===
        ctx_b, page_b = login(b, "bob")
        page_b.goto(BASE + "/datastudio")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_b.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_b, "销售分析")
        page_b.goto(BASE + "/workflows?tab=tasks")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.5)

        page_b.get_by_role("button", name=re.compile("新建任务|创建任务")).first.click()
        time.sleep(1.2)
        drawer = page_b.locator(".el-drawer:visible")
        drawer.get_by_placeholder("请输入任务名称").fill("acc591_sales_write")
        drawer.locator("[data-test=sql-space-datasource]").click()
        time.sleep(0.6)
        page_b.locator(".el-select-dropdown__item:visible", has_text="sales_doris").first.click()
        time.sleep(0.6)

        sql_ed = drawer.locator(".cm-content").first
        sql_ed.click()
        page_b.keyboard.insert_text(sql_text)
        time.sleep(0.8)

        task_resps = capture(page_b, r"/v1/tasks")
        drawer.get_by_role("button", name=re.compile("保\\s*存|创\\s*建|确\\s*定")).last.click()
        for _ in range(25):
            if task_resps:
                break
            page_b.wait_for_timeout(400)
        time.sleep(1.5)
        print("A3 UI save task:", task_resps, "toasts:", toasts(page_b))
        shot(page_b, "r05-a3-bob-task-saved")
        ctx_b.close()
        b.close()

    sales_task_id = None
    for code, body in task_resps:
        if code == 200 and isinstance(body, dict) and (body.get("data") or {}).get("id"):
            sales_task_id = body["data"]["id"]
    print("A3 sales_task_id from UI:", sales_task_id)
    results["a3_ui_task_create"] = {"task_id": sales_task_id, "responses": task_resps}

    bob_api = Api("bob")
    # Also verify API rejects SQL task without spaceDatasourceId
    st_miss, r_miss = bob_api.call("POST", "/v1/tasks?spaceId=2", {
        "spaceId": 2,
        "task": {
            "taskName": "acc591_no_ds",
            "taskCode": "acc591_no_ds",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "taskSql": "SELECT 1",
            "status": "draft",
        },
        "inputTableIds": [],
        "outputTableIds": [],
    })
    print("A3 API missing spaceDatasourceId:", st_miss, r_miss)
    results["a3_api_missing_ds"] = {"status": st_miss, "resp": r_miss}

    # Create workflow, deploy, online, execute
    st_wf, r_wf = bob_api.call("POST", "/v1/workflows?spaceId=2", {
        "spaceId": 2,
        "workflowName": "acc591_sales_wf",
        "description": "reverify anchor 3 & 5",
        "tasks": [{"taskId": sales_task_id, "entry": True, "exit": True}],
    })
    sales_wf_id = (r_wf.get("data") or {}).get("id")
    print("A3 create workflow:", st_wf, "wf_id=", sales_wf_id, r_wf.get("message"))
    st_d, r_d = bob_api.call("POST", f"/v1/workflows/{sales_wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
    st_o, r_o = bob_api.call("POST", f"/v1/workflows/{sales_wf_id}/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
    print("A3 deploy:", st_d, r_d.get("code"), r_d.get("message"))
    print("A3 online:", st_o, r_o.get("code"), r_o.get("message"))
    st_e, r_e = bob_api.call("POST", f"/v1/workflows/{sales_wf_id}/execute?spaceId=2", {})
    print("A3 execute:", st_e, r_e)

    inst1, log1 = poll_instance(proj_code, min_inst_id=0, timeout=75)
    rows1 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    print("A3 inst1:", inst1.get("id") if inst1 else None, inst1.get("state") if inst1 else None)
    print("A3 Doris rows after run 1:\n", rows1)
    if not rows1:
        print("A3 log tail:\n", log1[-1500:])
    results["a3_live"] = {
        "wf_id": sales_wf_id,
        "deploy": {"http": st_d, "code": r_d.get("code"), "msg": r_d.get("message")},
        "online": {"http": st_o, "code": r_o.get("code"), "msg": r_o.get("message")},
        "inst_id": inst1.get("id") if inst1 else None,
        "state": inst1.get("state") if inst1 else None,
        "doris_rows": rows1,
        "log_tail": log1[-1000:],
    }

    # === ANCHOR 4 LIVE: task writing odw_acc_sp_fin.ledger using sales_doris -> Doris permission error ===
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
    st_fw, r_fw = bob_api.call("POST", "/v1/workflows?spaceId=2", {
        "spaceId": 2,
        "workflowName": "acc591_fin_denied_wf",
        "tasks": [{"taskId": fin_task_id, "entry": True, "exit": True}],
    })
    fin_wf_id = (r_fw.get("data") or {}).get("id")
    d_f = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
    o_f = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
    print("A4 deploy/online:", d_f[0], d_f[1].get("code"), o_f[0], o_f[1].get("code"))
    min_id = inst1["id"] if inst1 else 0
    e_f = bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/execute?spaceId=2", {})
    print("A4 execute:", e_f)
    inst_fin, log_fin = poll_instance(proj_code, min_inst_id=min_id, timeout=75)
    fin_rows = dsql("SELECT COUNT(*) FROM odw_acc_sp_fin.ledger WHERE id = 99591;")
    denied_lines = [l for l in log_fin.splitlines() if "denied" in l.lower() or "privilege" in l.lower() or "error" in l.lower()][-6:]
    print("A4 inst_fin:", inst_fin.get("id") if inst_fin else None, inst_fin.get("state") if inst_fin else None, "fin_rows:", fin_rows)
    print("A4 error lines:\n", "\n".join(denied_lines))
    results["a4_live_fin_denied"] = {
        "inst_id": inst_fin.get("id") if inst_fin else None,
        "state": inst_fin.get("state") if inst_fin else None,
        "fin_rows": fin_rows,
        "denied_lines": denied_lines,
    }

    # === ANCHOR 5 LIVE: Rotate password SalesSched_2026_v2 -> SalesSched_2026_v3, update portal UI, re-run WITHOUT republishing ===
    ds_before_a5 = dolphin_get("/datasources?pageNo=1&pageSize=50")
    ds2_before = [x for x in (ds_before_a5.get("data") or {}).get("totalList", []) if x.get("name") == "odw_s2_ds2"][0]
    dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v3');")
    time.sleep(1.0)
    with sync_playwright() as p:
        b = p.chromium.launch()
        ctx_a, page_a = login(b, "alice")
        page_a.goto(BASE + "/datastudio")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.2)
        if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_a, "销售分析")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.2)
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.0)
        dlg = page_a.locator(".el-dialog:visible")
        dlg.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v3")
        rot_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if rot_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.5)
        print("A5 rotate UI save:", rot_resps, "toasts:", toasts(page_a))
        shot(page_a, "r06-a5-password-rotated")
        ctx_a.close()
        b.close()

    ds_after_a5 = dolphin_get("/datasources?pageNo=1&pageSize=50")
    ds2_after = [x for x in (ds_after_a5.get("data") or {}).get("totalList", []) if x.get("name") == "odw_s2_ds2"][0]
    same_id = (ds2_after["id"] == ds2_before["id"])
    print(f"A5 Dolphin odw_s2_ds2 id {ds2_before['id']} -> {ds2_after['id']} (same_id={same_id}), updateTime {ds2_before['updateTime']} -> {ds2_after['updateTime']}")

    min_id2 = inst_fin["id"] if inst_fin else (inst1["id"] if inst1 else 0)
    st_e2, r_e2 = bob_api.call("POST", f"/v1/workflows/{sales_wf_id}/execute?spaceId=2", {})
    print("A5 execute without republish:", st_e2, r_e2)
    inst_rot, log_rot = poll_instance(proj_code, min_inst_id=min_id2, timeout=75)
    rows2 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    print("A5 inst_rot:", inst_rot.get("id") if inst_rot else None, inst_rot.get("state") if inst_rot else None)
    print("A5 Doris rows after run 2 (expect 2 rows):\n", rows2)
    results["a5_rotation"] = {
        "same_id": same_id,
        "id_before": ds2_before["id"], "id_after": ds2_after["id"],
        "updateTime_before": ds2_before["updateTime"], "updateTime_after": ds2_after["updateTime"],
        "inst_id": inst_rot.get("id") if inst_rot else None,
        "state": inst_rot.get("state") if inst_rot else None,
        "doris_rows": rows2,
    }

    # === EXTRA CHECK B: MCP odw_create_task resolving datasourceName to space datasource ===
    print("=== EXTRA CHECK B: MCP odw_create_task ===")
    c_ok, err_ok, txt_ok = mcp_call("odw_create_task", {
        "spaceId": 2,
        "task": {
            "taskName": "acc591_mcp_sql_task",
            "taskCode": "acc591_mcp_sql_task",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "datasourceName": "sales_doris",
            "taskSql": "SELECT COUNT(*) FROM odw_acc_sp_sales.orders",
        },
        "inputTableIds": [],
        "outputTableIds": [orders_tid],
    }, user="bob")
    print("MCP odw_create_task (sales_doris):", c_ok, "isError=", err_ok, txt_ok[:600])

    c_bad, err_bad, txt_bad = mcp_call("odw_create_task", {
        "spaceId": 2,
        "task": {
            "taskName": "acc591_mcp_cross_space",
            "taskCode": "acc591_mcp_cross_space",
            "taskType": "batch",
            "engine": "dolphin",
            "dolphinNodeType": "SQL",
            "datasourceName": "fin_doris",
            "taskSql": "SELECT 1",
        },
        "inputTableIds": [],
        "outputTableIds": [orders_tid],
    }, user="bob")
    print("MCP odw_create_task (fin_doris cross-space):", c_bad, "isError=", err_bad, txt_bad[:400])

    mcp_db_row = mysql_exec("SELECT id, task_code, space_id, space_datasource_id, datasource_name, datasource_type FROM data_task WHERE task_code = 'acc591_mcp_sql_task';")
    print("MCP DB row:\n", mcp_db_row)
    results["mcp_create_task"] = {
        "valid_sales_doris": {"http": c_ok, "isError": err_ok, "text": txt_ok[:1000], "db_row": mcp_db_row},
        "cross_space_fin_doris": {"http": c_bad, "isError": err_bad, "text": txt_bad[:500]},
    }

    with open(os.path.join(SHOTS, "partA2_results.json"), "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print("=== PART A2 DONE ===")


if __name__ == "__main__":
    run()
