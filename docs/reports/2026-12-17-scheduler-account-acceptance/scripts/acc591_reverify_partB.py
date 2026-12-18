import http.cookiejar, json, os, re, subprocess, sys, time, urllib.error, urllib.parse, urllib.request
sys.path.insert(0, os.path.dirname(__file__))
from lib import BASE, Api, login, capture, toasts
from studio import switch_space
from playwright.sync_api import sync_playwright

SHOTS = os.path.join(os.path.dirname(__file__), "shots-591-reverify")
os.makedirs(SHOTS, exist_ok=True)
DOLPHIN_TOKEN = open("/Users/miliguo/project/odw-acc-space/dolphin-token").read().strip()
MCP_URL = "http://127.0.0.1:18382/api/mcp/"


def shot(page, name):
    p = os.path.join(SHOTS, name + ".png")
    page.screenshot(path=p, full_page=True)
    print(f"[SHOT] {p}")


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


def restore_dolphin_token():
    jar = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    req = urllib.request.Request(
        "http://127.0.0.1:18312/dolphinscheduler/login",
        data=urllib.parse.urlencode({"userName": "admin", "userPassword": "dolphinscheduler123"}).encode(),
        method="POST",
    )
    login_res = json.loads(op.open(req, timeout=15).read())
    session_id = login_res["data"]["sessionId"]
    req2 = urllib.request.Request(
        "http://127.0.0.1:18312/dolphinscheduler/access-tokens",
        data=urllib.parse.urlencode({"userId": "1", "expireTime": "2030-12-31 23:59:59", "token": DOLPHIN_TOKEN}).encode(),
        method="POST",
        headers={"sessionId": session_id},
    )
    tok_res = json.loads(op.open(req2, timeout=15).read())
    print("Restored Dolphin token:", tok_res.get("code"), tok_res.get("msg"))


def mcp_call(token, name, args, user="bob"):
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": name, "arguments": args}}
    h = {
        "Authorization": "Bearer " + token,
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
    admin_api = Api("admin")
    bob_api = Api("bob")

    # === 1. EXTRA CHECK B: MCP odw_create_task ===
    print("=== 1. MCP odw_create_task ===")
    st_tok, r_tok = admin_api.call("POST", "/v1/users/5/tokens", {"name": "acc591-reverify"})
    mcp_tok = (r_tok.get("data") or {}).get("token")
    print("Created fresh MCP token:", st_tok, "prefix=", (mcp_tok or "")[:12])
    c_ok, err_ok, txt_ok = mcp_call(mcp_tok, "odw_create_task", {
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
        "outputTableIds": [6],
    }, user="bob")
    print("MCP odw_create_task (sales_doris):", c_ok, "isError=", err_ok, txt_ok[:600])

    c_bad, err_bad, txt_bad = mcp_call(mcp_tok, "odw_create_task", {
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
        "outputTableIds": [6],
    }, user="bob")
    print("MCP odw_create_task (fin_doris cross-space):", c_bad, "isError=", err_bad, txt_bad[:400])

    mcp_db_row = mysql_exec("SELECT id, task_code, space_id, space_datasource_id, datasource_name, datasource_type FROM data_task WHERE task_code = 'acc591_mcp_sql_task';")
    print("MCP DB row:\n", mcp_db_row)
    results["mcp_create_task"] = {
        "valid_sales_doris": {"http": c_ok, "isError": err_ok, "text": txt_ok[:1000], "db_row": mcp_db_row},
        "cross_space_fin_doris": {"http": c_bad, "isError": err_bad, "text": txt_bad[:500]},
    }

    # === 2. ANCHOR 6a: Stop Dolphin -> save succeeds & 「调度未同步」; publish blocked ===
    print("=== 2. Stopping Dolphin container ===")
    subprocess.check_call(["docker", "stop", "odw-acc-sp-dolphin"])
    time.sleep(1.0)

    with sync_playwright() as p:
        b = p.chromium.launch()

        # alice saves sales_doris while Dolphin is stopped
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
        stop_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if stop_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.8)
        stop_toasts = toasts(page_a)
        unsynced_tags = page_a.locator("[data-testid=dolphin-unsynced-tag]").all_inner_texts()
        print("A6a Dolphin stopped -> save:", stop_resps, "toasts:", stop_toasts, "tags:", unsynced_tags)
        shot(page_a, "r07-a6-dolphin-stopped-unsynced")
        results["a6a_stopped_save"] = {"responses": stop_resps, "toasts": stop_toasts, "tags": unsynced_tags}

        # Publish workflow 3 while sales_doris is FAILED (API + UI)
        st_pub_api, r_pub_api = bob_api.call("POST", "/v1/workflows/3/publish?spaceId=2", {"operation": "deploy", "confirmDiff": True})
        print("A6a API publish while unsynced:", st_pub_api, r_pub_api)
        results["a6a_api_publish_blocked"] = {"status": st_pub_api, "resp": r_pub_api}

        # UI publish attempt as alice
        page_a.goto(BASE + "/workflows")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.5)
        wf_row = page_a.locator(".el-table__row", has_text="acc591_sales_wf").first
        if wf_row.count():
            pub_btn = wf_row.get_by_role("button", name=re.compile("发布")).first
            if pub_btn.count():
                pub_btn.click()
                time.sleep(1.2)
                # Click confirm if dialog opens
                pub_dlg = page_a.locator(".el-dialog:visible")
                if pub_dlg.count():
                    confirm_btn = pub_dlg.get_by_role("button", name=re.compile("确认|发布|部署")).last
                    if confirm_btn.count():
                        confirm_btn.click()
                        time.sleep(1.8)
                pub_toasts = toasts(page_a)
                print("A6a UI publish toasts:", pub_toasts)
                results["a6a_ui_publish_toasts"] = pub_toasts
                shot(page_a, "r08-a6-publish-blocked")

        # === 3. ANCHOR 7 & BUG #3 LAYOUT FIX: bob (DEVELOPER) vs alice (ADMIN) ===
        print("=== 3. Anchor 7 & Bug #3 layout check ===")
        ctx_b, page_b = login(b, "bob")
        page_b.goto(BASE + "/datastudio")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.2)
        if "销售分析" not in page_b.locator("[data-testid=space-switcher]").inner_text():
            switch_space(page_b, "销售分析")
        page_b.goto(BASE + "/workflows?tab=tasks")
        page_b.wait_for_load_state("networkidle")
        time.sleep(1.2)
        page_b.get_by_role("button", name=re.compile("新建任务|创建任务")).first.click()
        time.sleep(1.2)
        drawer_b = page_b.locator(".el-drawer:visible")
        drawer_b.locator("[data-test=sql-space-datasource]").click()
        time.sleep(0.6)
        page_b.locator(".el-select-dropdown__item:visible", has_text="sales_doris").first.click()
        time.sleep(0.8)

        hint_el = drawer_b.locator("[data-test=datasource-scheduler-hint]")
        warn_el = drawer_b.locator("[data-test=datasource-unsynced-warning]")
        hint_text = hint_el.inner_text()
        warn_text = warn_el.inner_text()
        admin_btn_count = warn_el.locator("button").count()
        hint_box = hint_el.bounding_box()
        warn_box = warn_el.bounding_box()
        on_own_line = bool(hint_box and warn_box and warn_box["y"] >= hint_box["y"] + hint_box["height"] - 1)
        print("A7 bob:", repr(hint_text), "|", repr(warn_text), "admin_btn_count=", admin_btn_count)
        print("A7 Bug #3 bounding boxes: hint=", hint_box, "warn=", warn_box, "on_own_line=", on_own_line)
        shot(page_b, "r09-a7-bob-warning-layout-fixed")
        results["a7_bob_bug3"] = {
            "hint_text": hint_text, "warn_text": warn_text,
            "admin_btn_count": admin_btn_count,
            "hint_box": hint_box, "warn_box": warn_box,
            "on_own_line": on_own_line,
        }
        ctx_b.close()

        # Alice admin warning check
        page_a.goto(BASE + "/workflows?tab=tasks")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.2)
        row_t = page_a.locator(".el-table__row", has_text="acc591_sales_write").first
        row_t.get_by_role("button", name="编辑").click()
        time.sleep(1.2)
        drawer_a = page_a.locator(".el-drawer:visible")
        a_warn_text = drawer_a.locator("[data-test=datasource-unsynced-warning]").inner_text()
        a_btn_count = drawer_a.locator("[data-test=datasource-unsynced-warning] button").count()
        print("A7 alice admin warning:", repr(a_warn_text), "admin_btn_count=", a_btn_count)
        shot(page_a, "r10-a7-alice-admin-warning")
        results["a7_alice_admin"] = {"warn_text": a_warn_text, "admin_btn_count": a_btn_count}

        # === 4. ANCHOR 6b: Restart Dolphin -> FIRST re-save syncs ===
        print("=== 4. Starting Dolphin container (Anchor 6b) ===")
        subprocess.check_call(["docker", "start", "odw-acc-sp-dolphin"])
        assert wait_dolphin_up(90), "Dolphin did not come back up"
        restore_dolphin_token()

        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.2)
        sales_row2 = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row2.get_by_role("button", name="编辑").click()
        time.sleep(1.0)
        dlg2 = page_a.locator(".el-dialog:visible")
        resave1_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg2.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if resave1_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.8)
        resave1_toasts = toasts(page_a)
        tags_after_resave1 = page_a.locator("[data-testid=dolphin-unsynced-tag]").all_inner_texts()
        print("A6b 1st re-save after start:", resave1_resps, "toasts:", resave1_toasts, "unsynced_tags:", tags_after_resave1)
        shot(page_a, "r11-a6-first-resave-synced")
        ds_after_6b = dolphin_get("/datasources?pageNo=1&pageSize=50")
        print("A6b Dolphin datasources:", json.dumps(ds_after_6b, ensure_ascii=False))
        results["a6b_first_resave"] = {
            "responses": resave1_resps, "toasts": resave1_toasts,
            "unsynced_tags": tags_after_resave1,
            "dolphin_datasources": ds_after_6b,
        }

        # === 5. DEDICATED BUG #2 KEEP-ALIVE RETRY TEST (docker restart while pool is warm -> 1st save succeeds) ===
        print("=== 5. Dedicated Bug #2 test: docker restart with warm keep-alive pool ===")
        subprocess.check_call(["docker", "restart", "odw-acc-sp-dolphin"])
        assert wait_dolphin_up(90), "Dolphin did not come back up after restart"
        restore_dolphin_token()

        # Immediately re-save ONCE via UI while backend RestClient still has warm-now-stale socket!
        page_a.goto(BASE + "/settings?tab=datasource")
        page_a.wait_for_load_state("networkidle")
        time.sleep(1.0)
        sales_row3 = page_a.locator(".el-table__row", has_text="sales_doris").first
        sales_row3.get_by_role("button", name="编辑").click()
        time.sleep(1.0)
        dlg3 = page_a.locator(".el-dialog:visible")
        bug2_resps = capture(page_a, r"/v1/spaces/2/datasources")
        dlg3.get_by_role("button", name="验证并保存").click()
        for _ in range(25):
            if bug2_resps:
                break
            page_a.wait_for_timeout(400)
        time.sleep(1.8)
        bug2_toasts = toasts(page_a)
        retry_logs = subprocess.check_output(
            ["docker", "logs", "--tail", "80", "odw-acc-sp-backend"],
            stderr=subprocess.STDOUT, text=True
        )
        retry_lines = [l for l in retry_logs.splitlines() if "Retrying Dolphin datasource sync" in l or "Synced space datasource 2" in l][-8:]
        print("Bug #2 1st save right after docker restart:", bug2_resps, "toasts:", bug2_toasts)
        print("Bug #2 backend retry logs:\n", "\n".join(retry_lines))
        results["bug2_warm_restart_first_save"] = {
            "responses": bug2_resps, "toasts": bug2_toasts, "retry_logs": retry_lines,
        }
        ctx_a.close()

        # === 6. EXTRA CHECK A: Space with no Dolphin binding -> 「尚未绑定调度环境」 ===
        print("=== 6. Extra Check A: Unbound space (dolphin_config_id = NULL) ===")
        st_sp, r_sp = admin_api.call("POST", "/v1/spaces", {
            "name": "未绑定测试空间",
            "dolphinConfigId": 2,
            "allUsersReadOnly": False,
        })
        unbound_space_id = (r_sp.get("data") or {}).get("id")
        print("Created test space:", st_sp, "id=", unbound_space_id)
        # Set dolphin_config_id = NULL and project_code = NULL (UI requires selecting a dolphinConfigId on create)
        mysql_exec(f"UPDATE space SET dolphin_config_id = NULL, project_code = NULL WHERE id = {unbound_space_id};")
        # Create datasource in this unbound space
        st_uds, r_uds = admin_api.call("POST", f"/v1/spaces/{unbound_space_id}/datasources", {
            "clusterId": 2,
            "clusterName": "unbound_doris",
            "sourceType": "DORIS",
            "isDefault": 1,
            "status": "active",
            "accounts": {
                "ADMIN": {"username": "odw_acc_sp_sales_sched", "password": "SalesSched_2026_v4"},
                "DEVELOPER": {"username": "odw_acc_sp_sales_sched", "password": "SalesSched_2026_v4"},
                "VIEWER": {"username": "odw_acc_sp_sales_sched", "password": "SalesSched_2026_v4"},
                "SCHEDULER": {"username": "odw_acc_sp_sales_sched", "password": "SalesSched_2026_v4"},
            },
        })
        uds_data = r_uds.get("data") or {}
        print("Created unbound_doris:", st_uds, "syncStatus=", uds_data.get("dolphinSyncStatus"), "err=", uds_data.get("dolphinSyncError"))

        ctx_adm, page_adm = login(b, "admin")
        page_adm.goto(BASE + "/datastudio")
        page_adm.wait_for_load_state("networkidle")
        time.sleep(1.2)
        switch_space(page_adm, "未绑定测试空间")
        page_adm.goto(BASE + "/settings?tab=datasource")
        page_adm.wait_for_load_state("networkidle")
        time.sleep(1.5)
        unbound_tag_text = page_adm.locator(".el-table__row", has_text="unbound_doris").inner_text()
        print("Unbound space datasource row text:", repr(unbound_tag_text))
        shot(page_adm, "r12-unbound-space-datasource")

        # Also click edit -> 验证并保存 to confirm warning toast
        page_adm.locator(".el-table__row", has_text="unbound_doris").first.get_by_role("button", name="编辑").click()
        time.sleep(1.0)
        dlg_u = page_adm.locator(".el-dialog:visible")
        dlg_u.get_by_role("button", name="验证并保存").click()
        time.sleep(1.5)
        unbound_save_toasts = toasts(page_adm)
        print("Unbound space re-save toasts:", unbound_save_toasts)

        # Check task edit drawer in unbound space
        page_adm.goto(BASE + "/workflows?tab=tasks")
        page_adm.wait_for_load_state("networkidle")
        time.sleep(1.2)
        page_adm.get_by_role("button", name=re.compile("新建任务|创建任务")).first.click()
        time.sleep(1.2)
        drawer_u = page_adm.locator(".el-drawer:visible")
        drawer_u.locator("[data-test=sql-space-datasource]").click()
        time.sleep(0.8)
        unbound_opts = [t.strip() for t in page_adm.locator(".el-select-dropdown__item:visible").all_inner_texts()]
        print("Unbound space task drawer dropdown opts:", unbound_opts)
        shot(page_adm, "r13-unbound-space-task-drawer")
        results["unbound_space"] = {
            "space_id": unbound_space_id,
            "api_create_sync_status": uds_data.get("dolphinSyncStatus"),
            "api_create_sync_error": uds_data.get("dolphinSyncError"),
            "datasource_row_text": unbound_tag_text,
            "resave_toasts": unbound_save_toasts,
            "task_drawer_dropdown_opts": unbound_opts,
        }
        ctx_adm.close()
        b.close()

    with open(os.path.join(SHOTS, "partB_results.json"), "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print("=== PART B DONE ===")


if __name__ == "__main__":
    run()
