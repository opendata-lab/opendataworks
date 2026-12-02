#!/usr/bin/env python3
"""Check 3: Doris Sink overwrite via CUSTOM_PROCESSING + custom_sql on Duplicate Key & Unique Key tables."""
import json

from common import (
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
    execute_workflow,
    login,
    run_seatunnel_task,
    run_sql_doris,
    run_sql_mysql,
    wait_dolphin,
)


def make_doris_overwrite_hocon(mysql_tbl, doris_tbl, label_prefix, strict=False):
    strict_cfg = ""
    if strict:
        strict_cfg = '      strict_mode = "true"\n      max_filter_ratio = "0"\n'
    return f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Jdbc {{
    url = "jdbc:mysql://{MYSQL_HOST}:3306/{MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "{MYSQL_USER}"
    password = ${{ODW_DS_102_SYNC_PWD}}
    query = "SELECT biz_date, order_id, city, amount FROM `{MYSQL_DB}`.`{mysql_tbl}` WHERE biz_date = '${{biz_date}}'"
  }}
}}

sink {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    query-port = {DORIS_FE_QUERY_PORT}
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "{doris_tbl}"
    sink.label-prefix = "{label_prefix}"
    sink.enable-2pc = "false"
    schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"
    data_save_mode = "CUSTOM_PROCESSING"
    custom_sql = "DELETE FROM {DORIS_DB}.{doris_tbl} WHERE biz_date = '${{biz_date}}'"
    doris.config {{
      format = "json"
      read_json_by_line = "true"
{strict_cfg}    }}
  }}
}}
"""


def run_suite(headers, project_code, env_code, key_type, doris_tbl, prefix):
    print(f"\n================ CHECK 3 ({key_type} KEY: {doris_tbl}) ================")
    # 1. Prepare MySQL source table (wider city/amount columns so we can later inject a violating row!)
    mysql_tbl = f"c3_src_{prefix}"
    run_sql_mysql(
        f"""
        DROP TABLE IF EXISTS {MYSQL_DB}.{mysql_tbl};
        CREATE TABLE {MYSQL_DB}.{mysql_tbl} (
            biz_date VARCHAR(10) NOT NULL,
            order_id BIGINT PRIMARY KEY,
            city VARCHAR(128) NOT NULL,
            amount VARCHAR(64) NOT NULL
        );
        INSERT INTO {MYSQL_DB}.{mysql_tbl} VALUES
            ('2026-11-29', 101, 'Beijing',  '100.00'),
            ('2026-11-29', 102, 'Shanghai', '200.00'),
            ('2026-11-30', 201, 'Beijing',  '300.00'),
            ('2026-11-30', 202, 'Shanghai', '400.00');
        """
    )

    # 2. Prepare Doris target table (DUPLICATE KEY or UNIQUE KEY) with stricter types: city VARCHAR(16), amount DECIMAL(10, 2)
    run_sql_doris(
        f"""
        DROP TABLE IF EXISTS {DORIS_DB}.{doris_tbl};
        CREATE TABLE {DORIS_DB}.{doris_tbl} (
            biz_date VARCHAR(10),
            order_id BIGINT,
            city VARCHAR(16),
            amount DECIMAL(10, 2)
        )
        {key_type} KEY(biz_date, order_id)
        DISTRIBUTED BY HASH(order_id) BUCKETS 1
        PROPERTIES ("replication_num" = "1");
        """
    )

    gparams = [{"prop": "biz_date", "direct": "IN", "type": "VARCHAR", "value": "2026-11-29"}]
    hocon_ok = make_doris_overwrite_hocon(mysql_tbl, doris_tbl, f"odw_pc_c3_{prefix}", strict=False)

    # Seed 2026-11-29 via Dolphin task
    r_seed = run_seatunnel_task(
        headers, project_code, env_code, "check3",
        f"c3_{prefix}_seed_1129", f"c3_{prefix}_seed_1129", hocon_ok,
        global_params=gparams, start_params={"biz_date": "2026-11-29"},
    )
    after_seed = run_sql_doris(f"SELECT biz_date, order_id, city, amount FROM {DORIS_DB}.{doris_tbl} ORDER BY biz_date, order_id;", user=DORIS_USER, password=DORIS_PWD)
    print(f"[{prefix}] After seed 2026-11-29 ({r_seed['state']}):\n{after_seed}")

    # Run 1 for 2026-11-30
    r_run1 = execute_workflow(
        headers, project_code, r_seed["wf_code"], "check3",
        f"c3_{prefix}_run1_1130", start_params={"biz_date": "2026-11-30"},
    )
    after_run1 = run_sql_doris(f"SELECT biz_date, order_id, city, amount FROM {DORIS_DB}.{doris_tbl} ORDER BY biz_date, order_id;", user=DORIS_USER, password=DORIS_PWD)
    print(f"[{prefix}] After Run 1 for 2026-11-30 ({r_run1['state']}):\n{after_run1}")

    # Modify 2026-11-30 source row (201 amount 300.00 -> 350.00) and Run 2 for 2026-11-30
    run_sql_mysql(f"UPDATE {MYSQL_DB}.{mysql_tbl} SET amount = '350.00' WHERE order_id = 201;")
    r_run2 = execute_workflow(
        headers, project_code, r_seed["wf_code"], "check3",
        f"c3_{prefix}_run2_1130", start_params={"biz_date": "2026-11-30"},
    )
    after_run2 = run_sql_doris(f"SELECT biz_date, order_id, city, amount FROM {DORIS_DB}.{doris_tbl} ORDER BY biz_date, order_id;", user=DORIS_USER, password=DORIS_PWD)
    print(f"[{prefix}] After Run 2 for 2026-11-30 ({r_run2['state']}):\n{after_run2}")

    # (b) Inject invalid data for 2026-11-30 so write FAILS AFTER delete ran (strict_mode=true, max_filter_ratio=0)
    # Row 202 gets non-numeric amount 'INVALID_DECIMAL' and overly long city name (60 chars > VARCHAR(16))
    run_sql_mysql(
        f"""
        UPDATE {MYSQL_DB}.{mysql_tbl}
        SET city = 'CITY_NAME_FAR_TOO_LONG_FOR_VARCHAR_SIXTEEN_COLUMN_LIMIT_XYZ',
            amount = 'NOT_A_NUMBER'
        WHERE order_id = 202;
        """
    )
    hocon_strict = make_doris_overwrite_hocon(mysql_tbl, doris_tbl, f"odw_pc_c3_{prefix}_fail", strict=True)
    r_fail = run_seatunnel_task(
        headers, project_code, env_code, "check3",
        f"c3_{prefix}_fail_after_delete", f"c3_{prefix}_fail_after_delete", hocon_strict,
        global_params=gparams, start_params={"biz_date": "2026-11-30"},
    )
    after_fail = run_sql_doris(f"SELECT biz_date, order_id, city, amount FROM {DORIS_DB}.{doris_tbl} ORDER BY biz_date, order_id;", user=DORIS_USER, password=DORIS_PWD)
    cnt_by_date = run_sql_doris(
        f"SELECT biz_date, COUNT(*) FROM {DORIS_DB}.{doris_tbl} GROUP BY biz_date ORDER BY biz_date;",
        user=DORIS_USER, password=DORIS_PWD,
    )
    print(f"[{prefix}] After write-failure run for 2026-11-30 ({r_fail['state']}):\nRows:\n{after_fail}\nCounts by date:\n{cnt_by_date}")

    return {
        "key_type": key_type,
        "table": doris_tbl,
        "seed_state": r_seed["state"],
        "run1_state": r_run1["state"],
        "run2_state": r_run2["state"],
        "fail_state": r_fail["state"],
        "after_seed": after_seed,
        "after_run1": after_run1,
        "after_run2": after_run2,
        "after_fail": after_fail,
        "counts_after_fail": cnt_by_date,
        "logs": {
            "seed": r_seed["tasks"][0]["log_path"],
            "run1": r_run1["tasks"][0]["log_path"],
            "run2": r_run2["tasks"][0]["log_path"],
            "fail": r_fail["tasks"][0]["log_path"],
        },
    }


def main():
    wait_dolphin()
    ensure_secrets_file()
    ensure_doris_base()
    headers = login()
    project_code, env_code = ensure_dolphin_project_and_env(headers)

    res_dup = run_suite(headers, project_code, env_code, "DUPLICATE", "c3_dup_orders", "dup")
    res_uniq = run_suite(headers, project_code, env_code, "UNIQUE", "c3_uniq_orders", "uniq")

    print("\n=== CHECK 3 SUMMARY ===")
    print(json.dumps({"duplicate_key": res_dup, "unique_key": res_uniq}, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
