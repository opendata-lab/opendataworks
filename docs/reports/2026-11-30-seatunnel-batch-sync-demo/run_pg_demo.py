#!/usr/bin/env python3
"""End-to-end verification of DolphinScheduler 3.2.2 + SeaTunnel 2.3.13 + PostgreSQL 16 <-> Doris 2.0.15."""
import json
import subprocess
import sys
import time
import urllib.parse
import urllib.request

DS_BASE = "http://127.0.0.1:12346/dolphinscheduler"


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


def login():
    res = http_req("POST", "/login", {"userName": "admin", "userPassword": "dolphinscheduler123"})
    assert res.get("code") == 0, f"Login failed: {res}"
    return {"sessionId": res["data"]["sessionId"]}


def run_sql_pg(sql):
    out = subprocess.check_output(
        ["docker", "exec", "-i", "st-demo-pg", "psql", "-U", "pgadmin", "-d", "demo_pgdb", "-t", "-A", "-F", "\t"],
        input=sql.encode("utf-8"),
        stderr=subprocess.PIPE,
    )
    return out.decode("utf-8").strip()


def run_sql_doris(sql):
    # Use dataagent-mysql's mysql client or docker run? Actually odw-doris-fe-1 doesn't have mysql client; check via python or mysql container.
    out = subprocess.check_output(
        ["docker", "exec", "-i", "dataagent-mysql", "mysql", "-h", "host.docker.internal", "-P", "9030", "-uroot", "-N", "-B"],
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
        tid, tname, tstate = t["id"], t["name"], t["state"]
        log_res = http_req("GET", f"/log/detail?taskInstanceId={tid}&skipLineNum=0&limit=500", headers=headers)
        msg = log_res.get("data", {}).get("message", "")
        all_logs[tname] = (tstate, msg)
        print(f"--- Task '{tname}' (id={tid}) state={tstate} ---")
        if tstate != "SUCCESS":
            print(msg[-3000:])
    return all_logs


def start_workflow(headers, project_code, wf_code, biz_date):
    before = http_req("GET", f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}", headers=headers)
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
        lst = http_req("GET", f"/projects/{project_code}/process-instances?pageNo=1&pageSize=20&processDefineCode={wf_code}", headers=headers)
        items = (lst.get("data") or {}).get("totalList", [])
        new_items = [i for i in items if i["id"] not in seen_ids]
        if new_items:
            print(f"[OK] Started process instance id={new_items[0]['id']}")
            return new_items[0]["id"]
    raise RuntimeError("No process instance appeared")


def main():
    wait_dolphin()
    headers = login()

    # Init isolated Doris tables for PG test
    run_sql_doris("""
CREATE DATABASE IF NOT EXISTS st_pg_demo_db;
CREATE TABLE IF NOT EXISTS st_pg_demo_db.ods_pg_orders (
    order_id BIGINT NOT NULL,
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    created_at DATETIME NOT NULL
)
UNIQUE KEY(order_id)
DISTRIBUTED BY HASH(order_id) BUCKETS 2
PROPERTIES ("replication_num" = "1");

CREATE TABLE IF NOT EXISTS st_pg_demo_db.ads_pg_summary (
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount DECIMAL(14, 2) NOT NULL
)
UNIQUE KEY(biz_date, region)
DISTRIBUTED BY HASH(region) BUCKETS 2
PROPERTIES ("replication_num" = "1");
TRUNCATE TABLE st_pg_demo_db.ods_pg_orders;
TRUNCATE TABLE st_pg_demo_db.ads_pg_summary;
""")
    print("[OK] Initialized Doris st_pg_demo_db")

    # Project
    proj_res = http_req("POST", "/projects", {"projectName": "odw-pg-demo", "description": "PG <-> Doris demo"}, headers=headers)
    assert proj_res["code"] == 0, proj_res
    project_code = proj_res["data"]["code"]

    # Doris SQL datasource
    ds_res = http_req(
        "POST",
        "/datasources",
        {
            "type": "MYSQL",
            "name": "doris_pg_demo",
            "note": "Doris 2.0.15",
            "host": "172.30.80.2",
            "port": 9030,
            "database": "st_pg_demo_db",
            "userName": "root",
            "password": "",
            "other": {},
        },
        headers=headers,
        form=False,
    )
    assert ds_res["code"] == 0, ds_res
    doris_ds_id = http_req("GET", "/datasources/list?type=MYSQL", headers=headers)["data"][0]["id"]

    # Dolphin Environment
    env_res = http_req(
        "POST",
        "/environment/create",
        {
            "name": "odw_seatunnel_pg_env",
            "config": (
                "export JAVA_HOME=/opt/java/openjdk\n"
                "export SEATUNNEL_HOME=/opt/seatunnel\n"
                "export PATH=$JAVA_HOME/bin:$SEATUNNEL_HOME/bin:$PATH\n"
                "source /etc/odw-sync-secrets.env\n"
            ),
            "description": "SeaTunnel PG demo env",
            "workerGroups": json.dumps(["default"]),
        },
        headers=headers,
    )
    assert env_res["code"] == 0, env_res
    env_code = http_req("GET", "/environment/query-environment-list", headers=headers)["data"][0]["code"]

    codes = http_req("GET", f"/projects/{project_code}/task-definition/gen-task-codes?genNum=3", headers=headers)["data"]
    c_in, c_agg, c_out = codes

    # Node 1: PostgreSQL 16 (non-public schema biz_schema) -> Doris 2.0.15 Stream Load
    hocon_pg_to_doris = """env {
  job.mode = "BATCH"
  parallelism = 1
}

source {
  Jdbc {
    url = "jdbc:postgresql://st-demo-pg:5432/demo_pgdb"
    driver = "org.postgresql.Driver"
    user = "st_pg_sync"
    password = ${ODW_PG_SYNC_PWD}
    query = "SELECT order_id, biz_date, region, amount, TO_CHAR(created_at, 'YYYY-MM-DD HH24:MI:SS') AS created_at FROM biz_schema.pg_orders WHERE biz_date = '${biz_date}'"
  }
}

sink {
  Doris {
    fenodes = "172.30.80.2:8030"
    username = "root"
    password = ""
    database = "st_pg_demo_db"
    table = "ods_pg_orders"
    sink.label-prefix = "st_pg_ods"
    sink.enable-2pc = "false"
    sink.enable-delete = "false"
    doris.config {
      format = "json"
      read_json_by_line = "true"
    }
  }
}
"""

    sql_agg = (
        "INSERT INTO st_pg_demo_db.ads_pg_summary (biz_date, region, order_cnt, total_amount) "
        "SELECT biz_date, region, COUNT(1) AS order_cnt, SUM(amount) AS total_amount "
        "FROM st_pg_demo_db.ods_pg_orders WHERE biz_date = '${biz_date}' GROUP BY biz_date, region"
    )

    # Node 3: Doris 2.0.15 -> PostgreSQL 16 (non-public schema app_schema, ON CONFLICT Upsert)
    hocon_doris_to_pg = """env {
  job.mode = "BATCH"
  parallelism = 1
}

source {
  Doris {
    fenodes = "172.30.80.2:8030"
    username = "root"
    password = ""
    database = "st_pg_demo_db"
    table = "ads_pg_summary"
    doris.filter.query = "biz_date = '${biz_date}'"
  }
}

sink {
  Jdbc {
    url = "jdbc:postgresql://st-demo-pg:5432/demo_pgdb"
    driver = "org.postgresql.Driver"
    user = "st_pg_sync"
    password = ${ODW_PG_SYNC_PWD}
    database = "demo_pgdb"
    table = "app_schema.ads_pg_summary"
    generate_sink_sql = true
    primary_keys = ["biz_date", "region"]
    enable_upsert = true
    batch_size = 1000
  }
}
"""

    task_defs = [
        {
            "code": c_in, "version": 1, "name": "sync_pg_to_doris_ods", "description": "PG 16 -> Doris 2.0.15",
            "taskType": "SEATUNNEL", "taskExecuteType": "BATCH", "isCache": "NO",
            "taskParams": {"localParams": [], "resourceList": [], "startupScript": "seatunnel.sh", "useCustom": True, "rawScript": hocon_pg_to_doris, "deployMode": "local", "others": ""},
            "flag": "YES", "taskPriority": "MEDIUM", "workerGroup": "default", "failRetryTimes": 0, "failRetryInterval": 1,
            "timeoutFlag": "CLOSE", "timeoutNotifyStrategy": "WARN", "timeout": 0, "delayTime": 0, "environmentCode": env_code,
        },
        {
            "code": c_agg, "version": 1, "name": "doris_pg_ods_to_ads", "description": "Doris SQL",
            "taskType": "SQL", "taskExecuteType": "BATCH", "isCache": "NO",
            "taskParams": {"localParams": [], "resourceList": [], "type": "MYSQL", "datasource": doris_ds_id, "sql": sql_agg, "sqlType": "1", "preStatements": [], "postStatements": [], "displayRows": 10},
            "flag": "YES", "taskPriority": "MEDIUM", "workerGroup": "default", "failRetryTimes": 0, "failRetryInterval": 1,
            "timeoutFlag": "CLOSE", "timeoutNotifyStrategy": "WARN", "timeout": 0, "delayTime": 0, "environmentCode": -1,
        },
        {
            "code": c_out, "version": 1, "name": "sync_doris_to_pg_ads", "description": "Doris 2.0.15 -> PG 16 Upsert",
            "taskType": "SEATUNNEL", "taskExecuteType": "BATCH", "isCache": "NO",
            "taskParams": {"localParams": [], "resourceList": [], "startupScript": "seatunnel.sh", "useCustom": True, "rawScript": hocon_doris_to_pg, "deployMode": "local", "others": ""},
            "flag": "YES", "taskPriority": "MEDIUM", "workerGroup": "default", "failRetryTimes": 0, "failRetryInterval": 1,
            "timeoutFlag": "CLOSE", "timeoutNotifyStrategy": "WARN", "timeout": 0, "delayTime": 0, "environmentCode": env_code,
        },
    ]
    rels = [
        {"name": "", "preTaskCode": 0, "preTaskVersion": 0, "postTaskCode": c_in, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
        {"name": "", "preTaskCode": c_in, "preTaskVersion": 1, "postTaskCode": c_agg, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
        {"name": "", "preTaskCode": c_agg, "preTaskVersion": 1, "postTaskCode": c_out, "postTaskVersion": 1, "conditionType": "NONE", "conditionParams": "{}"},
    ]
    locs = [{"taskCode": c_in, "x": 100, "y": 100}, {"taskCode": c_agg, "x": 400, "y": 100}, {"taskCode": c_out, "x": 700, "y": 100}]
    gparams = [{"prop": "biz_date", "direct": "IN", "type": "VARCHAR", "value": "2026-11-30"}]

    wf_name = f"pg_doris_e2e_{int(time.time())}"
    wf_res = http_req(
        "POST",
        f"/projects/{project_code}/process-definition",
        {
            "name": wf_name, "description": "PG16 -> Doris ODS -> Doris ADS -> PG16", "tenantCode": "default",
            "executionType": "PARALLEL", "timeout": 0, "globalParams": json.dumps(gparams),
            "taskDefinitionJson": json.dumps(task_defs), "taskRelationJson": json.dumps(rels), "locations": json.dumps(locs),
        },
        headers=headers,
    )
    assert wf_res["code"] == 0, wf_res
    wf_code = wf_res["data"]["code"]
    assert http_req("POST", f"/projects/{project_code}/process-definition/{wf_code}/release", {"name": wf_name, "releaseState": "ONLINE"}, headers=headers)["code"] == 0
    print(f"[OK] Workflow '{wf_name}' ONLINE")

    # Run 1
    print("\n=== RUN 1: PG 16 -> Doris 2.0.15 -> PG 16 (biz_date=2026-11-30) ===")
    inst1 = start_workflow(headers, project_code, wf_code, "2026-11-30")
    st1, _ = wait_process_instance(headers, project_code, inst1)
    logs1 = print_task_logs(headers, project_code, inst1)
    if st1 != "SUCCESS":
        sys.exit(1)

    print("Doris ods_pg_orders:\n" + run_sql_doris("SELECT * FROM st_pg_demo_db.ods_pg_orders ORDER BY order_id;"))
    pg_ads_1 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY region;")
    print("PG app_schema.ads_pg_summary (Run 1):\n" + pg_ads_1)
    assert "2026-11-30\tEast\t2\t300.00" in pg_ads_1, pg_ads_1
    assert "2026-11-30\tWest\t1\t420.00" in pg_ads_1, pg_ads_1
    for tname, (_, msg) in logs1.items():
        assert "st_pg_sync_pwd" not in msg, f"Password leaked in {tname}"
    print("[OK] Security check passed: st_pg_sync_pwd not in Dolphin logs!")

    # Run 2: update PG order 2003 (119.50 -> 219.50) and re-run for PG ON CONFLICT Upsert!
    print("\n=== RUN 2: Update PG order 2003 (119.50 -> 219.50) & re-run ===")
    run_sql_pg("UPDATE biz_schema.pg_orders SET amount = 219.50 WHERE order_id = 2003;")
    inst2 = start_workflow(headers, project_code, wf_code, "2026-11-30")
    st2, _ = wait_process_instance(headers, project_code, inst2)
    print_task_logs(headers, project_code, inst2)
    if st2 != "SUCCESS":
        sys.exit(1)

    pg_ads_2 = run_sql_pg("SELECT biz_date, region, order_cnt, total_amount FROM app_schema.ads_pg_summary ORDER BY region;")
    print("PG app_schema.ads_pg_summary (Run 2 after update):\n" + pg_ads_2)
    assert "2026-11-30\tEast\t2\t400.00" in pg_ads_2, pg_ads_2
    assert "2026-11-30\tWest\t1\t420.00" in pg_ads_2, pg_ads_2
    assert len(pg_ads_2.splitlines()) == 2, pg_ads_2
    print("\n[ALL PASSED] PostgreSQL 16 <-> Doris 2.0.15 full E2E + Upsert verified!")


if __name__ == "__main__":
    main()
