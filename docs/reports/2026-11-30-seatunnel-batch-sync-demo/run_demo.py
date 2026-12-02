#!/usr/bin/env python3
"""End-to-end verification of DolphinScheduler 3.2.2 + SeaTunnel 2.3.13 + Doris 2.0.15 <-> MySQL 8.0."""
import json
import subprocess
import sys
import time
import urllib.parse
import urllib.request

DS_BASE = "http://127.0.0.1:12345/dolphinscheduler"


def http_req(method, path, data=None, headers=None, form=True):
    url = DS_BASE + path
    hdrs = dict(headers or {})
    body = None
    if data is not None:
        if form:
            body = urllib.parse.urlencode(data).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/x-www-form-urlencoded")
        else:
            body = json.dumps(data).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=body, headers=hdrs, method=method)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def wait_dolphin():
    for i in range(60):
        try:
            with urllib.request.urlopen(DS_BASE + "/actuator/health", timeout=3) as r:
                if r.status == 200:
                    print(f"[OK] DolphinScheduler ready ({i*2}s)")
                    return
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("DolphinScheduler did not become ready in time")


def login_and_get_token():
    res = http_req("POST", "/login", {"userName": "admin", "userPassword": "dolphinscheduler123"})
    assert res.get("code") == 0, f"Login failed: {res}"
    session_id = res["data"]["sessionId"]
    print(f"[OK] Logged into DolphinScheduler 3.2.2 (sessionId={session_id[:8]}...)")
    return {"sessionId": session_id}


def run_sql_mysql(sql):
    out = subprocess.check_output(
        ["docker", "exec", "-i", "st-demo-mysql", "mysql", "-uroot", "-pdemo_root_pwd", "-N", "-B"],
        input=sql.encode("utf-8"),
        stderr=subprocess.PIPE,
    )
    return out.decode("utf-8").strip()


def run_sql_doris(sql):
    out = subprocess.check_output(
        ["docker", "exec", "-i", "st-demo-mysql", "mysql", "-h", "172.30.80.2", "-P", "9030", "-uroot", "-N", "-B"],
        input=sql.encode("utf-8"),
        stderr=subprocess.PIPE,
    )
    return out.decode("utf-8").strip()


def wait_process_instance(headers, project_code, inst_id, timeout=180):
    start = time.time()
    while time.time() - start < timeout:
        res = http_req("GET", f"/projects/{project_code}/process-instances/{inst_id}", headers=headers)
        state = res["data"]["state"]
        if state in ("SUCCESS", "FAILURE", "STOP", "NEED_FAULT_TOLERANCE"):
            elapsed = round(time.time() - start, 1)
            print(f"[DONE] Process instance {inst_id} finished with state={state} in {elapsed}s")
            return state, res["data"]
        time.sleep(2)
    raise TimeoutError(f"Process instance {inst_id} timed out")


def print_task_logs(headers, project_code, inst_id):
    tasks_res = http_req("GET", f"/projects/{project_code}/process-instances/{inst_id}/tasks", headers=headers)
    all_logs = {}
    for t in tasks_res["data"]["taskList"]:
        tid = t["id"]
        tname = t["name"]
        tstate = t["state"]
        log_res = http_req("GET", f"/log/detail?taskInstanceId={tid}&skipLineNum=0&limit=500", headers=headers)
        msg = log_res.get("data", {}).get("message", "")
        all_logs[tname] = (tstate, msg)
        print(f"--- Task '{tname}' (id={tid}) state={tstate} ---")
        if tstate != "SUCCESS":
            print(msg[-3000:])
    return all_logs


def main():
    wait_dolphin()
    headers = login_and_get_token()

    # 1. Create or find project
    proj_list = http_req("GET", "/projects/list", headers=headers)["data"]
    project = next((p for p in proj_list if p["name"] == "odw-seatunnel-demo"), None)
    if not project:
        res = http_req("POST", "/projects", {"projectName": "odw-seatunnel-demo", "description": "demo"}, headers=headers)
        assert res["code"] == 0, f"Create project failed: {res}"
        project = res["data"]
    project_code = project["code"]
    print(f"[OK] Project code={project_code}")

    # 2. Ensure Doris datasource in Dolphin (for SQL node)
    ds_list = http_req("GET", "/datasources/list?type=MYSQL", headers=headers)["data"] or []
    doris_ds = next((d for d in ds_list if d["name"] == "doris_st_demo"), None)
    if not doris_ds:
        ds_payload = {
            "type": "MYSQL",
            "name": "doris_st_demo",
            "note": "Doris 2.0.15 via MySQL protocol",
            "host": "172.30.80.2",
            "port": 9030,
            "database": "st_demo_db",
            "userName": "root",
            "password": "",
            "other": {},
        }
        res = http_req("POST", "/datasources", ds_payload, headers=headers, form=False)
        assert res["code"] == 0, f"Create Doris DS failed: {res}"
        ds_list = http_req("GET", "/datasources/list?type=MYSQL", headers=headers)["data"]
        doris_ds = next(d for d in ds_list if d["name"] == "doris_st_demo")
    doris_ds_id = doris_ds["id"]
    print(f"[OK] Doris SQL datasource id={doris_ds_id}")

    # 2b. Create or find Dolphin Environment (sets SEATUNNEL_HOME & JAVA_HOME for `sudo -i` login shells)
    env_list = http_req("GET", "/environment/query-environment-list", headers=headers)["data"] or []
    st_env = next((e for e in env_list if e["name"] == "odw_seatunnel_env"), None)
    if not st_env:
        env_config = (
            "export JAVA_HOME=/opt/java/openjdk\n"
            "export SEATUNNEL_HOME=/opt/seatunnel\n"
            "export PATH=$JAVA_HOME/bin:$SEATUNNEL_HOME/bin:$PATH\n"
            "source /etc/odw-sync-secrets.env\n"
        )
        res = http_req(
            "POST",
            "/environment/create",
            {
                "name": "odw_seatunnel_env",
                "config": env_config,
                "description": "SeaTunnel 2.3.13 runtime environment",
                "workerGroups": json.dumps(["default"]),
            },
            headers=headers,
        )
        assert res["code"] == 0, f"Create environment failed: {res}"
        env_list = http_req("GET", "/environment/query-environment-list", headers=headers)["data"]
        st_env = next(e for e in env_list if e["name"] == "odw_seatunnel_env")
    env_code = st_env["code"]
    print(f"[OK] Dolphin Environment 'odw_seatunnel_env' code={env_code}")

    # 3. Generate 3 task codes
    codes = http_req("GET", f"/projects/{project_code}/task-definition/gen-task-codes?genNum=3", headers=headers)["data"]
    c_ingest, c_agg, c_export = codes
    print(f"[OK] Task codes: ingest={c_ingest}, agg={c_agg}, export={c_export}")

    # HOCON for Node 1: MySQL 8.0 -> Doris 2.0.15 (Stream Load)
    # Note: HOCON env-var substitution requires UNQUOTED ${ENV_VAR};
    # DolphinScheduler replaces ${biz_date} inside quotes before SeaTunnel parses HOCON.
    hocon_mysql_to_doris = """env {
  job.mode = "BATCH"
  parallelism = 1
}

source {
  Jdbc {
    url = "jdbc:mysql://st-demo-mysql:3306/demo_biz?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "st_sync"
    password = ${ODW_MYSQL_SYNC_PWD}
    query = "SELECT order_id, biz_date, city, amount, status, DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i:%s') AS updated_at FROM demo_biz.orders WHERE biz_date = '${biz_date}'"
  }
}

sink {
  Doris {
    fenodes = "172.30.80.2:8030"
    username = "root"
    password = ""
    database = "st_demo_db"
    table = "ods_orders"
    sink.label-prefix = "st_ods_orders"
    sink.enable-2pc = "false"
    sink.enable-delete = "false"
    doris.config {
      format = "json"
      read_json_by_line = "true"
    }
  }
}
"""

    # SQL for Node 2: Doris ODS -> ADS
    sql_ods_to_ads = (
        "INSERT INTO st_demo_db.ads_order_summary (biz_date, city, order_cnt, total_amount) "
        "SELECT biz_date, city, COUNT(1) AS order_cnt, SUM(amount) AS total_amount "
        "FROM st_demo_db.ods_orders WHERE biz_date = '${biz_date}' GROUP BY biz_date, city"
    )

    # HOCON for Node 3: Doris 2.0.15 -> MySQL 8.0 (Upsert)
    hocon_doris_to_mysql = """env {
  job.mode = "BATCH"
  parallelism = 1
}

source {
  Doris {
    fenodes = "172.30.80.2:8030"
    username = "root"
    password = ""
    database = "st_demo_db"
    table = "ads_order_summary"
    doris.filter.query = "biz_date = '${biz_date}'"
  }
}

sink {
  Jdbc {
    url = "jdbc:mysql://st-demo-mysql:3306/demo_app?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true&serverTimezone=Asia/Shanghai"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "st_sync"
    password = ${ODW_MYSQL_SYNC_PWD}
    database = "demo_app"
    table = "ads_order_summary"
    generate_sink_sql = true
    primary_keys = ["biz_date", "city"]
    enable_upsert = true
    batch_size = 1000
  }
}
"""

    task_definitions = [
        {
            "code": c_ingest,
            "version": 1,
            "name": "sync_mysql_to_doris_ods",
            "description": "MySQL -> Doris 2.0.15 via SeaTunnel Zeta Local",
            "taskType": "SEATUNNEL",
            "taskExecuteType": "BATCH",
            "isCache": "NO",
            "taskParams": {
                "localParams": [],
                "resourceList": [],
                "startupScript": "seatunnel.sh",
                "useCustom": True,
                "rawScript": hocon_mysql_to_doris,
                "deployMode": "local",
                "others": "",
            },
            "flag": "YES",
            "taskPriority": "MEDIUM",
            "workerGroup": "default",
            "failRetryTimes": 0,
            "failRetryInterval": 1,
            "timeoutFlag": "CLOSE",
            "timeoutNotifyStrategy": "WARN",
            "timeout": 0,
            "delayTime": 0,
            "environmentCode": env_code,
        },
        {
            "code": c_agg,
            "version": 1,
            "name": "doris_ods_to_ads_sql",
            "description": "Doris SQL aggregation",
            "taskType": "SQL",
            "taskExecuteType": "BATCH",
            "isCache": "NO",
            "taskParams": {
                "localParams": [],
                "resourceList": [],
                "type": "MYSQL",
                "datasource": doris_ds_id,
                "sql": sql_ods_to_ads,
                "sqlType": "1",
                "preStatements": [],
                "postStatements": [],
                "displayRows": 10,
            },
            "flag": "YES",
            "taskPriority": "MEDIUM",
            "workerGroup": "default",
            "failRetryTimes": 0,
            "failRetryInterval": 1,
            "timeoutFlag": "CLOSE",
            "timeoutNotifyStrategy": "WARN",
            "timeout": 0,
            "delayTime": 0,
            "environmentCode": -1,
        },
        {
            "code": c_export,
            "version": 1,
            "name": "sync_doris_to_mysql_ads",
            "description": "Doris 2.0.15 -> MySQL 8.0 via SeaTunnel Zeta Local (Upsert)",
            "taskType": "SEATUNNEL",
            "taskExecuteType": "BATCH",
            "isCache": "NO",
            "taskParams": {
                "localParams": [],
                "resourceList": [],
                "startupScript": "seatunnel.sh",
                "useCustom": True,
                "rawScript": hocon_doris_to_mysql,
                "deployMode": "local",
                "others": "",
            },
            "flag": "YES",
            "taskPriority": "MEDIUM",
            "workerGroup": "default",
            "failRetryTimes": 0,
            "failRetryInterval": 1,
            "timeoutFlag": "CLOSE",
            "timeoutNotifyStrategy": "WARN",
            "timeout": 0,
            "delayTime": 0,
            "environmentCode": env_code,
        },
    ]

    task_relations = [
        {"name": "", "preTaskCode": 0, "preTaskVersion": 0, "postTaskCode": c_ingest, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
        {"name": "", "preTaskCode": c_ingest, "preTaskVersion": 1, "postTaskCode": c_agg, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
        {"name": "", "preTaskCode": c_agg, "preTaskVersion": 1, "postTaskCode": c_export, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
    ]
    locations = [
        {"taskCode": c_ingest, "x": 100, "y": 100},
        {"taskCode": c_agg, "x": 400, "y": 100},
        {"taskCode": c_export, "x": 700, "y": 100},
    ]
    global_params = [{"prop": "biz_date", "direct": "IN", "type": "VARCHAR", "value": "2026-11-30"}]

    # Create workflow
    wf_name = f"doris_mysql_seatunnel_e2e_{int(time.time())}"
    wf_res = http_req(
        "POST",
        f"/projects/{project_code}/process-definition",
        {
            "name": wf_name,
            "description": "MySQL -> Doris ODS -> Doris ADS -> MySQL ADS",
            "tenantCode": "default",
            "executionType": "PARALLEL",
            "timeout": 0,
            "globalParams": json.dumps(global_params),
            "taskDefinitionJson": json.dumps(task_definitions),
            "taskRelationJson": json.dumps(task_relations),
            "locations": json.dumps(locations),
        },
        headers=headers,
    )
    assert wf_res["code"] == 0, f"Create workflow failed: {wf_res}"
    wf_code = wf_res["data"]["code"]
    print(f"[OK] Created workflow '{wf_name}' code={wf_code}")

    # Release ONLINE
    rel_res = http_req(
        "POST",
        f"/projects/{project_code}/process-definition/{wf_code}/release",
        {"name": wf_name, "releaseState": "ONLINE"},
        headers=headers,
    )
    assert rel_res["code"] == 0, f"Release workflow failed: {rel_res}"
    print("[OK] Workflow released ONLINE")

    # Clean target tables first
    run_sql_doris("TRUNCATE TABLE st_demo_db.ods_orders; TRUNCATE TABLE st_demo_db.ads_order_summary;")
    run_sql_mysql("TRUNCATE TABLE demo_app.ads_order_summary;")

    def start_workflow(headers, project_code, wf_code, biz_date):
        before = http_req(
            "GET",
            f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
            headers=headers,
        )
        seen_ids = {item["id"] for item in (before.get("data") or {}).get("totalList", [])}
        start_res = http_req(
            "POST",
            f"/projects/{project_code}/executors/start-process-instance",
            {
                "processDefinitionCode": wf_code,
                "scheduleTime": "",
                "failureStrategy": "END",
                "warningType": "NONE",
                "warningGroupId": "0",
                "execType": "START_PROCESS",
                "runMode": "RUN_MODE_SERIAL",
                "processInstancePriority": "MEDIUM",
                "workerGroup": "default",
                "tenantCode": "default",
                "dryRun": "0",
                "startParams": json.dumps({"biz_date": biz_date}),
            },
            headers=headers,
        )
        assert start_res["code"] == 0, f"Start workflow failed: {start_res}"
        for _ in range(30):
            time.sleep(1)
            lst = http_req(
                "GET",
                f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}",
                headers=headers,
            )
            items = (lst.get("data") or {}).get("totalList", [])
            new_items = [i for i in items if i["id"] not in seen_ids]
            if new_items:
                inst_id = new_items[0]["id"]
                print(f"[OK] Started process instance id={inst_id}")
                return inst_id
        raise RuntimeError("Process instance did not appear after start-process-instance")


    # === RUN 1: Initial full E2E run ===
    print("\n=== RUN 1: Initial E2E (biz_date=2026-11-30) ===")
    inst1_id = start_workflow(headers, project_code, wf_code, "2026-11-30")
    state1, _ = wait_process_instance(headers, project_code, inst1_id)
    logs1 = print_task_logs(headers, project_code, inst1_id)
    if state1 != "SUCCESS":
        sys.exit(1)

    print("Doris ods_orders:\n" + run_sql_doris("SELECT * FROM st_demo_db.ods_orders ORDER BY order_id;"))
    print("Doris ads_order_summary:\n" + run_sql_doris("SELECT * FROM st_demo_db.ads_order_summary ORDER BY city;"))
    mysql_ads_1 = run_sql_mysql("SELECT * FROM demo_app.ads_order_summary ORDER BY city;")
    print("MySQL demo_app.ads_order_summary (Run 1):\n" + mysql_ads_1)

    # Check credential leakage in logs
    for tname, (_, msg) in logs1.items():
        if "st_sync_pwd" in msg:
            print(f"[SECURITY FAIL] Plaintext password leaked in task '{tname}' log!")
            sys.exit(2)
    print("[OK] Security check passed: plaintext password 'st_sync_pwd' did NOT appear in any Dolphin task log!")

    # === RUN 2: Modify source order & re-run same biz_date to verify idempotent Upsert ===
    print("\n=== RUN 2: Modify order 1004 (50.25 -> 150.25) & re-run for idempotency/upsert ===")
    run_sql_mysql("UPDATE demo_biz.orders SET amount = 150.25 WHERE order_id = 1004;")
    inst2_id = start_workflow(headers, project_code, wf_code, "2026-11-30")
    state2, _ = wait_process_instance(headers, project_code, inst2_id)
    print_task_logs(headers, project_code, inst2_id)
    if state2 != "SUCCESS":
        sys.exit(1)

    mysql_ads_2 = run_sql_mysql("SELECT * FROM demo_app.ads_order_summary ORDER BY city;")
    print("MySQL demo_app.ads_order_summary (Run 2 after update):\n" + mysql_ads_2)
    assert "Beijing\t2\t350.25" in mysql_ads_2, f"Expected Beijing updated to 350.25, got:\n{mysql_ads_2}"
    assert "Shanghai\t1\t310.75" in mysql_ads_2, f"Expected Shanghai 310.75, got:\n{mysql_ads_2}"
    assert len(mysql_ads_2.splitlines()) == 2, f"Expected exactly 2 rows, got:\n{mysql_ads_2}"
    print("\n[ALL PASSED] Full 3-node DolphinScheduler 3.2.2 + SeaTunnel 2.3.13 + Doris 2.0.15 <-> MySQL 8.0 E2E verified!")


if __name__ == "__main__":
    main()
