#!/usr/bin/env python3
"""Check 2: MySQL DATETIME/TIMESTAMP and PG TIMESTAMP/TIMESTAMPTZ direct SELECT -> Doris DATETIME."""
import json
import subprocess

from common import (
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
    PG_DB,
    PG_HOST,
    PG_SCHEMA,
    PG_USER,
    ensure_dolphin_project_and_env,
    ensure_doris_base,
    ensure_secrets_file,
    login,
    run_seatunnel_task,
    run_sql_doris,
    run_sql_mysql,
    run_sql_pg,
    wait_dolphin,
)


def inspect_timezones():
    info = {}
    info["mysql_tz"] = run_sql_mysql("SELECT @@global.time_zone, @@session.time_zone, @@system_time_zone, NOW();")
    info["pg_tz"] = run_sql_pg("SELECT current_setting('TimeZone'), current_setting('log_timezone'), NOW();")
    info["doris_tz"] = run_sql_doris("SHOW VARIABLES LIKE '%time_zone%';", user=DORIS_USER, password=DORIS_PWD)
    info["doris_now"] = run_sql_doris("SELECT NOW();", user=DORIS_USER, password=DORIS_PWD)
    info["dolphin_os_tz"] = subprocess.check_output(
        ["docker", "exec", DOLPHIN_CONTAINER, "bash", "-c", "date '+%Y-%m-%d %H:%M:%S %Z %z'"]
    ).decode().strip()
    info["dolphin_jvm_tz"] = subprocess.check_output(
        ["docker", "exec", DOLPHIN_CONTAINER, "bash", "-c", "/opt/java/openjdk/bin/java -XshowSettings:properties -version 2>&1 | grep user.timezone || echo unset"]
    ).decode().strip()
    print("=== TIMEZONE ENVIRONMENT ===")
    print(json.dumps(info, indent=2, ensure_ascii=False))
    return info


def main():
    wait_dolphin()
    ensure_secrets_file()
    ensure_doris_base()
    headers = login()
    project_code, env_code = ensure_dolphin_project_and_env(headers)

    tz_info = inspect_timezones()

    # --- Setup MySQL table with DATETIME and TIMESTAMP ---
    # Insert using explicit session time_zone = '+08:00' for one check or server default?
    # First check with default server session, AND test explicit session timezone behavior!
    run_sql_mysql(
        f"""
        DROP TABLE IF EXISTS {MYSQL_DB}.c2_mysql_times;
        CREATE TABLE {MYSQL_DB}.c2_mysql_times (
            id INT PRIMARY KEY,
            label VARCHAR(32) NOT NULL,
            dt_col DATETIME NOT NULL,
            ts_col TIMESTAMP NOT NULL
        );
        INSERT INTO {MYSQL_DB}.c2_mysql_times (id, label, dt_col, ts_col) VALUES
            (1, 'winter_morning', '2026-01-15 08:30:45', '2026-01-15 08:30:45'),
            (2, 'summer_late',    '2026-07-15 23:45:10', '2026-07-15 23:45:10');
        """
    )
    mysql_src_default_tz = run_sql_mysql(f"SELECT id, label, dt_col, ts_col FROM {MYSQL_DB}.c2_mysql_times ORDER BY id;")
    mysql_src_shanghai_tz = run_sql_mysql(
        f"SET time_zone = '+08:00'; SELECT id, label, dt_col, ts_col FROM {MYSQL_DB}.c2_mysql_times ORDER BY id;"
    )
    print("\nMySQL source (default session tz):\n" + mysql_src_default_tz)
    print("\nMySQL source (session tz = +08:00):\n" + mysql_src_shanghai_tz)

    # Create three Doris target tables for MySQL: without serverTimezone, with serverTimezone=Asia/Shanghai, and with serverTimezone=UTC
    for tbl in ("c2_doris_from_mysql_default", "c2_doris_from_mysql_shanghai", "c2_doris_from_mysql_utc"):
        run_sql_doris(
            f"""
            DROP TABLE IF EXISTS {DORIS_DB}.{tbl};
            CREATE TABLE {DORIS_DB}.{tbl} (
                id INT,
                label VARCHAR(32),
                dt_col DATETIME,
                ts_col DATETIME
            )
            UNIQUE KEY(id)
            DISTRIBUTED BY HASH(id) BUCKETS 1
            PROPERTIES ("replication_num" = "1");
            """
        )

    # 2a-1: MySQL -> Doris (NO serverTimezone in JDBC URL)
    hocon_mysql_default = f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Jdbc {{
    url = "jdbc:mysql://{MYSQL_HOST}:3306/{MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "{MYSQL_USER}"
    password = ${{ODW_DS_102_SYNC_PWD}}
    query = "SELECT id, label, dt_col, ts_col FROM `{MYSQL_DB}`.`c2_mysql_times`"
  }}
}}

sink {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    query-port = {DORIS_FE_QUERY_PORT}
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c2_doris_from_mysql_default"
    sink.label-prefix = "odw_pc_c2_mysql_def"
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
    r2a1 = run_seatunnel_task(headers, project_code, env_code, "check2", "c2a1_mysql_default_tz", "c2a1_mysql_default", hocon_mysql_default)
    doris_mysql_def = run_sql_doris(f"SELECT id, label, dt_col, ts_col FROM {DORIS_DB}.c2_doris_from_mysql_default ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    print("\nDoris c2_doris_from_mysql_default:\n" + doris_mysql_def)

    # 2a-2: MySQL -> Doris (WITH serverTimezone=Asia/Shanghai in JDBC URL)
    hocon_mysql_sh = hocon_mysql_default.replace(
        "allowPublicKeyRetrieval=true",
        "allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    ).replace("c2_doris_from_mysql_default", "c2_doris_from_mysql_shanghai").replace("odw_pc_c2_mysql_def", "odw_pc_c2_mysql_sh")
    r2a2 = run_seatunnel_task(headers, project_code, env_code, "check2", "c2a2_mysql_shanghai_tz", "c2a2_mysql_shanghai", hocon_mysql_sh)
    doris_mysql_sh = run_sql_doris(f"SELECT id, label, dt_col, ts_col FROM {DORIS_DB}.c2_doris_from_mysql_shanghai ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    print("\nDoris c2_doris_from_mysql_shanghai:\n" + doris_mysql_sh)

    # 2a-3: MySQL -> Doris (WITH serverTimezone=UTC in JDBC URL, matching MySQL server TZ while Worker JVM is Asia/Shanghai)
    hocon_mysql_utc = hocon_mysql_default.replace(
        "allowPublicKeyRetrieval=true",
        "allowPublicKeyRetrieval=true&serverTimezone=UTC",
    ).replace("c2_doris_from_mysql_default", "c2_doris_from_mysql_utc").replace("odw_pc_c2_mysql_def", "odw_pc_c2_mysql_utc")
    r2a3 = run_seatunnel_task(headers, project_code, env_code, "check2", "c2a3_mysql_utc_tz", "c2a3_mysql_utc", hocon_mysql_utc)
    doris_mysql_utc = run_sql_doris(f"SELECT id, label, dt_col, ts_col FROM {DORIS_DB}.c2_doris_from_mysql_utc ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    print("\nDoris c2_doris_from_mysql_utc:\n" + doris_mysql_utc)

    # --- Setup PG table with TIMESTAMP and TIMESTAMPTZ ---
    run_sql_pg(
        f"""
        DROP TABLE IF EXISTS {PG_SCHEMA}.c2_pg_times;
        CREATE TABLE {PG_SCHEMA}.c2_pg_times (
            id INT PRIMARY KEY,
            label VARCHAR(32) NOT NULL,
            ts_col TIMESTAMP NOT NULL,
            tstz_col TIMESTAMPTZ NOT NULL
        );
        INSERT INTO {PG_SCHEMA}.c2_pg_times (id, label, ts_col, tstz_col) VALUES
            (1, 'winter_utc_literal',    '2026-01-15 08:30:45', '2026-01-15 08:30:45+00:00'),
            (2, 'winter_plus8_literal',  '2026-01-15 08:30:45', '2026-01-15 08:30:45+08:00'),
            (3, 'summer_utc_literal',    '2026-07-15 23:45:10', '2026-07-15 23:45:10+00:00'),
            (4, 'summer_minus7_literal', '2026-07-15 23:45:10', '2026-07-15 23:45:10-07:00');
        GRANT SELECT ON {PG_SCHEMA}.c2_pg_times TO {PG_USER};
        """
    )
    pg_src_default = run_sql_pg(
        f"SELECT id, label, ts_col, tstz_col, tstz_col AT TIME ZONE 'UTC', tstz_col AT TIME ZONE 'Asia/Shanghai' "
        f"FROM {PG_SCHEMA}.c2_pg_times ORDER BY id;"
    )
    print("\nPG source (id | label | ts_col | tstz_col | tstz@UTC | tstz@Asia/Shanghai):\n" + pg_src_default)

    run_sql_doris(
        f"""
        DROP TABLE IF EXISTS {DORIS_DB}.c2_doris_from_pg;
        CREATE TABLE {DORIS_DB}.c2_doris_from_pg (
            id INT,
            label VARCHAR(32),
            ts_col DATETIME,
            tstz_col DATETIME
        )
        UNIQUE KEY(id)
        DISTRIBUTED BY HASH(id) BUCKETS 1
        PROPERTIES ("replication_num" = "1");
        """
    )

    # 2b: PG -> Doris direct SELECT (no TO_CHAR)
    hocon_pg = f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Jdbc {{
    url = "jdbc:postgresql://{PG_HOST}:5432/{PG_DB}"
    driver = "org.postgresql.Driver"
    user = "{PG_USER}"
    password = ${{ODW_DS_103_SYNC_PWD}}
    query = "SELECT id, label, ts_col, tstz_col FROM \\"{PG_SCHEMA}\\".\\"c2_pg_times\\""
  }}
}}

sink {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    query-port = {DORIS_FE_QUERY_PORT}
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c2_doris_from_pg"
    sink.label-prefix = "odw_pc_c2_pg"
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
    r2b = run_seatunnel_task(headers, project_code, env_code, "check2", "c2b_pg_direct", "c2b_pg_direct", hocon_pg)
    doris_pg = run_sql_doris(f"SELECT id, label, ts_col, tstz_col FROM {DORIS_DB}.c2_doris_from_pg ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    print("\nDoris c2_doris_from_pg:\n" + doris_pg)

    print("\n=== CHECK 2 SUMMARY ===")
    print(json.dumps({
        "timezones": tz_info,
        "c2a1_state": r2a1["state"],
        "c2a2_state": r2a2["state"],
        "c2a3_state": r2a3["state"],
        "c2b_state": r2b["state"],
        "mysql_src_default_tz": mysql_src_default_tz,
        "mysql_src_shanghai_tz": mysql_src_shanghai_tz,
        "doris_mysql_default": doris_mysql_def,
        "doris_mysql_shanghai": doris_mysql_sh,
        "doris_mysql_utc": doris_mysql_utc,
        "pg_src": pg_src_default,
        "doris_pg": doris_pg,
    }, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
