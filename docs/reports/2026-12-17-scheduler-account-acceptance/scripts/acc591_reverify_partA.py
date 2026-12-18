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
    # Read space 2 project_code from DB
    proj_code = int(mysql_exec("SELECT project_code FROM space WHERE id = 2;").strip().splitlines()[-1].strip())
    orders_tid = int(mysql_exec("SELECT id FROM data_table WHERE db_name='odw_acc_sp_sales' AND table_name='orders' AND deleted=0 LIMIT 1;").strip().splitlines()[-1].strip())
    print(f"Space 2 project_code={proj_code}, orders_tid={orders_tid}")

    # Clean any old test rows in Doris
    dsql("DELETE FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    dsql("DELETE FROM odw_acc_sp_fin.ledger WHERE id = 99591;")

    # --- Setup fin_doris in space 3 (财务) as admin via API ---
    admin_api = Api("admin")
    st_f, r_f = admin_api.call("POST", "/v1/spaces/3/datasources", {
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
    fin_ds = r_f.get("data") or {}
    fin_ds_id = fin_ds.get("id")
    print("CREATE fin_doris (space 3):", st_f, "id=", fin_ds_id, "sync=", fin_ds.get("dolphinSyncStatus"), "err=", fin_ds.get("dolphinSyncError"))
    results["fin_doris_create"] = {
        "status": st_f, "id": fin_ds_id,
        "dolphinSyncStatus": fin_ds.get("dolphinSyncStatus"),
        "dolphinDatasourceId": fin_ds.get("dolphinDatasourceId"),
        "dolphinSyncError": fin_ds.get("dolphinSyncError"),
    }

    with sync_playwright() as p:
        b = p.chromium.launch()

        # === ANCHOR 1 (UI) & ANCHOR 2 (UI): alice in 销售分析 ===
        ctx_a, page_a = login(b, "alice")
        page_a.goto(BASE + "/datastudio")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        if "销售分析" not in page_a.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_a, "销售分析")
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        shot(page_a, "r01-a1-upgrade-synced")
        unsynced_tags = page_a.locator("[data-testid=dolphin-unsynced-tag]").all_inner_texts()
        print("A1 alice datasource list unsynced tags (expect []):", unsynced_tags)
        results["a1_ui_unsynced_tags"] = unsynced_tags

        # Edit sales_doris
        sales_row = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        dlg = page_a.locator(".el-dialog:visible")
        sched_user_input = dlg.locator("input[aria-label='调度用户名']")
        sched_pw_input = dlg.locator("input[aria-label='调度密码']")
        pre_sched_user = sched_user_input.input_value()
        print("A1 pre-filled scheduler user:", pre_sched_user)
        results["a1_prefilled_sched_user"] = pre_sched_user

        # Anchor 2a: Empty scheduler username -> rejected
        sched_user_input.fill("")
        dlg.get_by_role("button", name="验证并保存").click()
        time.sleep(1.2)
        empty_msgs = toasts(page_a)
        print("A2 empty scheduler username -> toasts:", empty_msgs, "dialog_open:", dlg.is_visible())
        results["a2_empty_rejected"] = {"toasts": empty_msgs, "dialog_still_open": dlg.is_visible()}
        shot(page_a, "r02-a2-empty-rejected")

        # Anchor 2b: Set odw_acc_sp_sales_sched + SalesSched_2026 -> save
        save_resps = capture(page_a, r"/v1/spaces/2/datasources")
        sched_user_input.fill("odw_acc_sp_sales_sched")
        sched_pw_input.fill("SalesSched_2026")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if save_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.8)
        save_toasts = toasts(page_a)
        print("A2 save response:", save_resps, "toasts:", save_toasts)
        results["a2_save"] = {"responses": save_resps, "toasts": save_toasts}
        shot(page_a, "r03-a2-sales-doris-synced")

        ds_after_a2 = dolphin_get("/datasources?pageNo=1&pageSize=50")
        print("A2 Dolphin datasources:", json.dumps(ds_after_a2, ensure_ascii=False))
        results["a2_dolphin_datasources"] = ds_after_a2
        ds2_item = [x for x in (ds_after_a2.get("data") or {}).get("totalList", []) if x.get("name") == "odw_s2_ds2"][0]
        ds2_id_before_rot = ds2_item["id"]
        ds2_upd_before_rot = ds2_item["updateTime"]

        # === ANCHOR 3 (UI + Live) & ANCHOR 4 (UI + API + Live): bob in 销售分析 ===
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
        time.sleep(1.5)
        drawer = page_b.locator(".el-drawer:visible")
        ds_select = drawer.locator("[data-test=sql-space-datasource]")
        if ds_select.count() == 0:
            drawer.locator(".el-form-item", has_text="任务类型").locator(".el-select").click()
            time.sleep(0.5)
            page_b.locator(".el-select-dropdown__item:visible", has_text="SQL").first.click()
            time.sleep(0.8)

        ds_select.click()
        time.sleep(0.8)
        dropdown_opts = [t.strip() for t in page_b.locator(".el-select-dropdown__item:visible").all_inner_texts()]
        print("A3/A4 bob dropdown options:", dropdown_opts)
        results["a3_a4_bob_dropdown_opts"] = dropdown_opts
        shot(page_b, "r04-a3-a4-bob-dropdown")

        # Select sales_doris
        page_b.locator(".el-select-dropdown__item:visible", has_text="sales_doris").first.click()
        time.sleep(0.8)
        sched_hint = drawer.locator("[data-test=datasource-scheduler-hint]").all_inner_texts()
        unsynced_warn = drawer.locator("[data-test=datasource-unsynced-warning]").all_inner_texts()
        print("A3 bob sched_hint:", sched_hint, "unsynced_warn (expect []):", unsynced_warn)
        results["a3_bob_sched_hint"] = sched_hint
        results["a3_bob_unsynced_warn"] = unsynced_warn

        # Fill task details via UI
        drawer.locator("input[placeholder*='任务名称']").first.fill("acc591_sales_write")
        code_inp = drawer.locator("input[placeholder*='任务编码']")
        if code_inp.count():
            code_inp.first.fill("acc591_sales_write")
        sql_text = (
            "INSERT INTO odw_acc_sp_sales.orders (id, region_id, amount, dt, note, note2) "
            "VALUES (99591, 1, 88.50, '2026-12-17', SUBSTR(CURRENT_USER(), 18, 20), SUBSTR(CURRENT_USER(), 38, 20))"
        )
        # Fill SQL editor (textarea or CodeMirror)
        sql_ta = drawer.locator("textarea").last
        if sql_ta.is_visible():
            sql_ta.fill(sql_text)
        else:
            cm = drawer.locator(".cm-content").first
            cm.click()
            page_b.keyboard.press("Meta+A")
            page_b.keyboard.insert_text(sql_text)
        time.sleep(0.6)

        task_resps = capture(page_b, r"/v1/tasks")
        drawer.get_by_role("button", name=re.compile("保\\s*存|创\\s*建|确\\s*定")).last.click()
        for _ in range(25):
            if task_resps:
                break
            page_b.wait_for_timeout(400)
        time.sleep(1.5)
        print("A3 UI save task response:", task_resps, "toasts:", toasts(page_b))
        shot(page_b, "r05-a3-bob-task-saved")
        ctx_b.close()

        # Verify task id in DB (fallback create via API if UI form needed output table)
        bob_api = Api("bob")
        st_tl, r_tl = bob_api.call("GET", "/v1/tasks?spaceId=2&keyword=acc591_sales_write")
        t_rows = (r_tl.get("data") or {}).get("records") or (r_tl.get("data") or [])
        if isinstance(t_rows, dict):
            t_rows = t_rows.get("records") or []
        sales_task_id = t_rows[0]["id"] if t_rows else None
        if not sales_task_id:
            print("UI task save did not persist (checking why), creating via API with outputTableIds")
            st_ct, r_ct = bob_api.call("POST", "/v1/tasks?spaceId=2", {
                "spaceId": 2,
                "task": {
                    "taskName": "acc591_sales_write",
                    "taskCode": "acc591_sales_write",
                    "taskType": "batch",
                    "engine": "dolphin",
                    "dolphinNodeType": "SQL",
                    "dolphinFlag": "YES",
                    "spaceDatasourceId": 2,
                    "retryTimes": 0,
                    "taskSql": sql_text,
                    "status": "draft",
                },
                "inputTableIds": [],
                "outputTableIds": [orders_tid],
            })
            print("A3 API create task:", st_ct, r_ct)
            sales_task_id = (r_ct.get("data") or {}).get("id")
            results["a3_task_created_via"] = "api_fallback"
        else:
            results["a3_task_created_via"] = "ui"
        results["a3_sales_task_id"] = sales_task_id
        print("A3 sales_task_id:", sales_task_id, "created_via:", results["a3_task_created_via"])

        # Create workflow, deploy, online, execute
        st_wf, r_wf = bob_api.call("POST", "/v1/workflows?spaceId=2", {
            "spaceId": 2,
            "workflowName": "acc591_sales_wf",
            "description": "reverify anchor 3 & 5",
            "tasks": [{"taskId": sales_task_id, "nodeAttrs": {"x": 100, "y": 100}}],
            "edges": [],
        })
        sales_wf_id = (r_wf.get("data") or {}).get("id")
        print("A3 create workflow:", st_wf, "wf_id=", sales_wf_id)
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
            "deploy_code": r_d.get("code"), "online_code": r_o.get("code"),
            "inst_id": inst1.get("id") if inst1 else None,
            "state": inst1.get("state") if inst1 else None,
            "doris_rows": rows1,
        }

        # === ANCHOR 4: Isolation (API cross-space + Dolphin fin write denied) ===
        st_opt3, r_opt3 = bob_api.call("GET", "/v1/spaces/3/datasources/options")
        st_post_fin, r_post_fin = bob_api.call("POST", "/v1/tasks?spaceId=2", {
            "spaceId": 2,
            "task": {
                "taskName": "acc591_cross_space_post",
                "taskCode": "acc591_cross_space_post",
                "taskType": "batch",
                "engine": "dolphin",
                "dolphinNodeType": "SQL",
                "spaceDatasourceId": fin_ds_id,
                "taskSql": "SELECT 1",
                "status": "draft",
            },
            "inputTableIds": [],
            "outputTableIds": [],
        })
        st_put_fin, r_put_fin = bob_api.call("PUT", f"/v1/tasks/{sales_task_id}?spaceId=2", {
            "spaceId": 2,
            "task": {
                "taskName": "acc591_sales_write",
                "taskCode": "acc591_sales_write",
                "taskType": "batch",
                "engine": "dolphin",
                "dolphinNodeType": "SQL",
                "spaceDatasourceId": fin_ds_id,
                "taskSql": sql_text,
                "status": "draft",
            },
            "inputTableIds": [],
            "outputTableIds": [orders_tid],
        })
        print("A4 API cross-space:", st_opt3, r_opt3.get("message"), "| POST:", st_post_fin, r_post_fin.get("message"), "| PUT:", st_put_fin, r_put_fin.get("message"))
        results["a4_api_isolation"] = {
            "options_space3": {"status": st_opt3, "msg": r_opt3.get("message")},
            "post_fin_ds": {"status": st_post_fin, "msg": r_post_fin.get("message")},
            "put_fin_ds": {"status": st_put_fin, "msg": r_put_fin.get("message")},
        }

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
        st_fw, r_fw = bob_api.call("POST", "/v1/workflows?spaceId=2", {
            "spaceId": 2,
            "workflowName": "acc591_fin_denied_wf",
            "description": "reverify anchor 4 fin denied",
            "tasks": [{"taskId": fin_task_id, "nodeAttrs": {"x": 100, "y": 100}}],
            "edges": [],
        })
        fin_wf_id = (r_fw.get("data") or {}).get("id")
        bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/publish?spaceId=2", {"operation": "online", "confirmDiff": True})
        min_id = inst1["id"] if inst1 else 0
        bob_api.call("POST", f"/v1/workflows/{fin_wf_id}/execute?spaceId=2", {})
        inst_fin, log_fin = poll_instance(proj_code, min_inst_id=min_id, timeout=75)
        fin_rows = dsql("SELECT COUNT(*) FROM odw_acc_sp_fin.ledger WHERE id = 99591;")
        denied_line = next((l for l in log_fin.splitlines() if "denied" in l.lower() or "access" in l.lower() or "privilege" in l.lower()), "")
        print("A4 inst_fin:", inst_fin.get("id") if inst_fin else None, inst_fin.get("state") if inst_fin else None, "fin_rows:", fin_rows)
        print("A4 denied_line:", denied_line)
        results["a4_live_fin_denied"] = {
            "inst_id": inst_fin.get("id") if inst_fin else None,
            "state": inst_fin.get("state") if inst_fin else None,
            "fin_rows": fin_rows,
            "denied_line": denied_line,
        }

        # === ANCHOR 5: Password rotation without republishing ===
        print("=== A5: Rotating odw_acc_sp_sales_sched password in Doris to SalesSched_2026_v2 ===")
        dsql("SET PASSWORD FOR 'odw_acc_sp_sales_sched'@'%' = PASSWORD('SalesSched_2026_v2');")
        time.sleep(1.0)
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.2)
        sales_row2 = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row2.get_by_role("button", name="编辑").click()
        time.sleep(1.0)
        dlg2 = page_a.locator(".el-dialog:visible")
        dlg2.locator("input[aria-label='调度密码']").fill("SalesSched_2026_v2")
        rot_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg2.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if rot_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.8)
        rot_toasts = toasts(page_a)
        print("A5 rotate save response:", rot_resps, "toasts:", rot_toasts)
        shot(page_a, "r06-a5-password-rotated")
        ctx_a.close()
        b.close()

    ds_after_a5 = dolphin_get("/datasources?pageNo=1&pageSize=50")
    ds2_after = [x for x in (ds_after_a5.get("data") or {}).get("totalList", []) if x.get("name") == "odw_s2_ds2"][0]
    same_id = (ds2_after["id"] == ds2_id_before_rot)
    print(f"A5 Dolphin odw_s2_ds2 id before={ds2_id_before_rot}, after={ds2_after['id']}, same_id={same_id}, updateTime {ds2_upd_before_rot} -> {ds2_after['updateTime']}")

    # Re-run sales_wf WITHOUT republishing!
    min_id2 = inst_fin["id"] if inst_fin else (inst1["id"] if inst1 else 0)
    st_e2, r_e2 = bob_api.call("POST", f"/v1/workflows/{sales_wf_id}/execute?spaceId=2", {})
    print("A5 execute without republish:", st_e2, r_e2)
    inst_rot, log_rot = poll_instance(proj_code, min_inst_id=min_id2, timeout=75)
    rows2 = dsql("SELECT id, note, note2 FROM odw_acc_sp_sales.orders WHERE id = 99591;")
    print("A5 inst_rot:", inst_rot.get("id") if inst_rot else None, inst_rot.get("state") if inst_rot else None)
    print("A5 Doris rows after run 2 (expect 2 rows):\n", rows2)
    results["a5_rotation"] = {
        "same_id": same_id,
        "id_before": ds2_id_before_rot, "id_after": ds2_after["id"],
        "updateTime_before": ds2_upd_before_rot, "updateTime_after": ds2_after["updateTime"],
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

    with open(os.path.join(SHOTS, "partA_results.json"), "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print("=== PART A DONE ===")


if __name__ == "__main__":
    run()
