#!/usr/bin/env python3
"""Check 1: Doris password via env var (/etc/odw-sync-secrets.env) + full paginated log audit."""
import json
import subprocess
import sys

from common import (
    ALL_SECRETS,
    DOLPHIN_CONTAINER,
    DORIS_DB,
    DORIS_FE_HOST,
    DORIS_FE_HTTP_PORT,
    DORIS_FE_QUERY_PORT,
    DORIS_PWD,
    DORIS_USER,
    MYSQL_DB,
    MYSQL_HOST,
    MYSQL_USER,
    ensure_dolphin_project_and_env,
    ensure_doris_base,
    ensure_secrets_file,
    login,
    run_seatunnel_task,
    run_sql_doris,
    run_sql_mysql,
    wait_dolphin,
)


def main():
    wait_dolphin()
    ensure_secrets_file()
    ensure_doris_base()
    headers = login()
    project_code, env_code = ensure_dolphin_project_and_env(headers)

    # Verify container env does NOT contain ODW_DS_101_SYNC_PWD directly (must come from /etc/odw-sync-secrets.env)
    env_check = subprocess.run(
        ["docker", "exec", DOLPHIN_CONTAINER, "bash", "-c", "printenv ODW_DS_101_SYNC_PWD || true"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    container_env_val = env_check.stdout.decode().strip()
    assert container_env_val == "", f"Unexpected container env ODW_DS_101_SYNC_PWD={container_env_val!r}"
    perm_check = subprocess.check_output(
        ["docker", "exec", DOLPHIN_CONTAINER, "stat", "-c", "%a %U:%G %n", "/etc/odw-sync-secrets.env"]
    ).decode().strip()
    print(f"[OK] Secrets file verified: {perm_check} (and container env ODW_DS_101_SYNC_PWD is empty)")

    # Verify Doris dedicated user requires password (empty password rejected)
    no_pwd_ok = False
    try:
        run_sql_doris("SELECT 1;", user=DORIS_USER, password="")
        no_pwd_ok = True
    except RuntimeError as e:
        print(f"[OK] Doris user '{DORIS_USER}' rejected empty password as expected: {str(e).splitlines()[-1]}")
    assert not no_pwd_ok, f"Doris user {DORIS_USER} unexpectedly allowed empty password!"

    # Prepare MySQL & Doris tables
    run_sql_mysql(
        f"""
        DROP TABLE IF EXISTS {MYSQL_DB}.c1_src_orders;
        DROP TABLE IF EXISTS {MYSQL_DB}.c1_dst_orders;
        CREATE TABLE {MYSQL_DB}.c1_src_orders (
            id BIGINT PRIMARY KEY,
            biz_date VARCHAR(10) NOT NULL,
            note VARCHAR(64) NOT NULL,
            amount DECIMAL(12, 2) NOT NULL
        );
        INSERT INTO {MYSQL_DB}.c1_src_orders VALUES
            (1, '2026-12-01', 'alpha', 10.50),
            (2, '2026-12-01', 'beta', 20.75);
        CREATE TABLE {MYSQL_DB}.c1_dst_orders (
            id BIGINT PRIMARY KEY,
            biz_date VARCHAR(10) NOT NULL,
            note VARCHAR(64) NOT NULL,
            amount DECIMAL(12, 2) NOT NULL
        );
        """
    )
    run_sql_doris(
        f"""
        DROP TABLE IF EXISTS {DORIS_DB}.c1_doris_orders;
        CREATE TABLE {DORIS_DB}.c1_doris_orders (
            id BIGINT,
            biz_date VARCHAR(10),
            note VARCHAR(64),
            amount DECIMAL(12, 2)
        )
        UNIQUE KEY(id)
        DISTRIBUTED BY HASH(id) BUCKETS 1
        PROPERTIES ("replication_num" = "1");
        """
    )

    all_runs = []

    # 1a: Success - MySQL -> Doris Sink (unquoted password = ${ODW_DS_101_SYNC_PWD})
    hocon_sink_ok = f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Jdbc {{
    url = "jdbc:mysql://{MYSQL_HOST}:3306/{MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "{MYSQL_USER}"
    password = ${{ODW_DS_102_SYNC_PWD}}
    query = "SELECT id, biz_date, note, amount FROM `{MYSQL_DB}`.`c1_src_orders`"
  }}
}}

sink {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    query-port = {DORIS_FE_QUERY_PORT}
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c1_doris_orders"
    sink.label-prefix = "odw_pc_c1_sink"
    sink.enable-2pc = "false"
    schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"
    data_save_mode = "APPEND_DATA"
    doris.config {{
      format = "json"
      read_json_by_line = "true"
    }}
  }}
}}
"""
    r1a = run_seatunnel_task(headers, project_code, env_code, "check1", "c1a_doris_sink_success", "c1a_doris_sink", hocon_sink_ok)
    all_runs.append(("c1a_doris_sink_success", r1a))

    doris_rows = run_sql_doris(f"SELECT id, biz_date, note, amount FROM {DORIS_DB}.c1_doris_orders ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    print("Doris c1_doris_orders after 1a:\n" + doris_rows)

    # 1b: Success - Doris Source -> MySQL Sink (unquoted password = ${ODW_DS_101_SYNC_PWD})
    hocon_src_ok = f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c1_doris_orders"
    doris.read.field = "id,biz_date,note,amount"
    doris.filter.query = "biz_date = '2026-12-01'"
  }}
}}

sink {{
  Jdbc {{
    url = "jdbc:mysql://{MYSQL_HOST}:3306/{MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "{MYSQL_USER}"
    password = ${{ODW_DS_102_SYNC_PWD}}
    database = "{MYSQL_DB}"
    table = "c1_dst_orders"
    generate_sink_sql = true
    primary_keys = ["id"]
    enable_upsert = true
    schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"
    data_save_mode = "APPEND_DATA"
    batch_size = 1000
  }}
}}
"""
    r1b = run_seatunnel_task(headers, project_code, env_code, "check1", "c1b_doris_source_success", "c1b_doris_source", hocon_src_ok)
    all_runs.append(("c1b_doris_source_success", r1b))

    mysql_rows = run_sql_mysql(f"SELECT id, biz_date, note, amount FROM {MYSQL_DB}.c1_dst_orders ORDER BY id;")
    print("MySQL c1_dst_orders after 1b:\n" + mysql_rows)

    # 1c: Failure - Doris Sink with non-existent table (still using ${ODW_DS_101_SYNC_PWD})
    hocon_sink_fail = hocon_sink_ok.replace('table = "c1_doris_orders"', 'table = "c1_missing_tbl"').replace("odw_pc_c1_sink", "odw_pc_c1_sink_fail")
    r1c = run_seatunnel_task(headers, project_code, env_code, "check1", "c1c_doris_sink_fail", "c1c_doris_sink_fail", hocon_sink_fail)
    all_runs.append(("c1c_doris_sink_fail", r1c))

    # 1d: Failure - Doris Source auth failure (wrong username, real ${ODW_DS_101_SYNC_PWD})
    hocon_src_auth_fail = hocon_src_ok.replace(f'username = "{DORIS_USER}"', 'username = "odw_pc_wrong_user"')
    r1d = run_seatunnel_task(headers, project_code, env_code, "check1", "c1d_doris_source_auth_fail", "c1d_doris_source_auth_fail", hocon_src_auth_fail)
    all_runs.append(("c1d_doris_source_auth_fail", r1d))

    # 1e: Failure - Doris Sink auth failure (wrong username, real ${ODW_DS_101_SYNC_PWD})
    hocon_sink_auth_fail = hocon_sink_ok.replace(f'username = "{DORIS_USER}"', 'username = "odw_pc_wrong_user"').replace("odw_pc_c1_sink", "odw_pc_c1_auth_fail")
    r1e = run_seatunnel_task(headers, project_code, env_code, "check1", "c1e_doris_sink_auth_fail", "c1e_doris_sink_auth_fail", hocon_sink_auth_fail)
    all_runs.append(("c1e_doris_sink_auth_fail", r1e))

    summary = []
    any_leak = False
    for name, r in all_runs:
        for t in r["tasks"]:
            leaked = t["leaked_secrets"]
            if leaked:
                any_leak = True
            has_var_ref = "${ODW_DS_101_SYNC_PWD}" in t["log_text"]
            summary.append({
                "run": name,
                "state": t["state"],
                "task_id": t["task_id"],
                "pages": t["pages"],
                "lines": t["lines"],
                "has_var_ref": has_var_ref,
                "leaked_secrets": leaked,
                "log_path": t["log_path"],
            })

    print("\n=== CHECK 1 SUMMARY ===")
    print(json.dumps(summary, indent=2))
    assert r1a["state"] == "SUCCESS", "1a Doris Sink sync failed"
    assert r1b["state"] == "SUCCESS", "1b Doris Source sync failed"
    assert doris_rows == "1\t2026-12-01\talpha\t10.50\n2\t2026-12-01\tbeta\t20.75", f"Unexpected doris rows: {doris_rows!r}"
    assert mysql_rows == doris_rows, f"Unexpected mysql rows: {mysql_rows!r}"
    assert r1c["state"] == "FAILURE", "1c expected FAILURE"
    assert r1d["state"] == "FAILURE", "1d expected FAILURE"
    assert r1e["state"] == "FAILURE", "1e expected FAILURE"
    assert not any_leak, f"Plaintext password leaked in logs! {summary}"
    print("[PASS] Check 1 complete: Doris Sink & Source work with ${ODW_DS_101_SYNC_PWD}, 0 secret leaks across all pages of success & failure logs.")


if __name__ == "__main__":
    main()
