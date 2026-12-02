#!/usr/bin/env python3
"""Check 4: Sink defaults (schema_save_mode=ERROR_WHEN_SCHEMA_NOT_EXIST, Jdbc enable_upsert=false, Doris query-port)."""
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
    PG_DB,
    PG_HOST,
    PG_SCHEMA,
    PG_USER,
    ensure_dolphin_project_and_env,
    ensure_doris_base,
    ensure_secrets_file,
    execute_workflow,
    login,
    run_seatunnel_task,
    run_sql_doris,
    run_sql_mysql,
    run_sql_pg,
    wait_dolphin,
)


def main():
    wait_dolphin()
    ensure_secrets_file()
    ensure_doris_base()
    headers = login()
    project_code, env_code = ensure_dolphin_project_and_env(headers)

    # Prepare source tables (MySQL and Doris) and target tables (Doris, MySQL, PG)
    run_sql_mysql(
        f"""
        DROP TABLE IF EXISTS {MYSQL_DB}.c4_src_mysql;
        DROP TABLE IF EXISTS {MYSQL_DB}.c4_mysql_existing;
        DROP TABLE IF EXISTS {MYSQL_DB}.c4_mysql_missing;
        DROP TABLE IF EXISTS {MYSQL_DB}.c4_mysql_pk;
        CREATE TABLE {MYSQL_DB}.c4_src_mysql (
            id BIGINT PRIMARY KEY,
            val VARCHAR(32) NOT NULL
        );
        INSERT INTO {MYSQL_DB}.c4_src_mysql VALUES (1, 'one'), (2, 'two');
        CREATE TABLE {MYSQL_DB}.c4_mysql_existing (
            id BIGINT PRIMARY KEY,
            val VARCHAR(32) NOT NULL
        );
        CREATE TABLE {MYSQL_DB}.c4_mysql_pk (
            id BIGINT PRIMARY KEY,
            val VARCHAR(32) NOT NULL
        );
        """
    )

    run_sql_pg(
        f"""
        DROP TABLE IF EXISTS {PG_SCHEMA}.c4_pg_existing;
        DROP TABLE IF EXISTS {PG_SCHEMA}.c4_pg_missing;
        DROP TABLE IF EXISTS {PG_SCHEMA}.c4_pg_pk;
        CREATE TABLE {PG_SCHEMA}.c4_pg_existing (
            id BIGINT PRIMARY KEY,
            val VARCHAR(32) NOT NULL
        );
        CREATE TABLE {PG_SCHEMA}.c4_pg_pk (
            id BIGINT PRIMARY KEY,
            val VARCHAR(32) NOT NULL
        );
        GRANT SELECT, INSERT, UPDATE, DELETE ON {PG_SCHEMA}.c4_pg_existing, {PG_SCHEMA}.c4_pg_pk TO {PG_USER};
        """
    )

    run_sql_doris(
        f"""
        DROP TABLE IF EXISTS {DORIS_DB}.c4_src_doris;
        DROP TABLE IF EXISTS {DORIS_DB}.c4_doris_existing;
        DROP TABLE IF EXISTS {DORIS_DB}.c4_doris_missing;
        CREATE TABLE {DORIS_DB}.c4_src_doris (
            id BIGINT,
            val VARCHAR(32)
        )
        UNIQUE KEY(id)
        DISTRIBUTED BY HASH(id) BUCKETS 1
        PROPERTIES ("replication_num" = "1");
        INSERT INTO {DORIS_DB}.c4_src_doris VALUES (1, 'one'), (2, 'two');

        CREATE TABLE {DORIS_DB}.c4_doris_existing (
            id BIGINT,
            val VARCHAR(32)
        )
        UNIQUE KEY(id)
        DISTRIBUTED BY HASH(id) BUCKETS 1
        PROPERTIES ("replication_num" = "1");
        """
    )

    results = {}

    # --- 4a-1: Doris Sink existing table + schema_save_mode=ERROR_WHEN_SCHEMA_NOT_EXIST + explicit query-port=9030 ---
    def hocon_doris_sink(table, query_port, label):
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
    query = "SELECT id, val FROM `{MYSQL_DB}`.`c4_src_mysql`"
  }}
}}

sink {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    query-port = {query_port}
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "{table}"
    sink.label-prefix = "{label}"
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

    r_d_exist = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4a1_doris_existing_qport9030", "c4a1_doris_existing",
        hocon_doris_sink("c4_doris_existing", DORIS_FE_QUERY_PORT, "odw_pc_c4_dexist"),
    )
    doris_exist_rows = run_sql_doris(f"SELECT id, val FROM {DORIS_DB}.c4_doris_existing ORDER BY id;", user=DORIS_USER, password=DORIS_PWD)
    results["doris_existing_qport9030"] = {
        "state": r_d_exist["state"],
        "rows": doris_exist_rows,
        "log_path": r_d_exist["tasks"][0]["log_path"],
    }

    # --- 4a-2: Doris Sink missing table + schema_save_mode=ERROR_WHEN_SCHEMA_NOT_EXIST + query-port=9030 ---
    r_d_miss = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4a2_doris_missing_qport9030", "c4a2_doris_missing",
        hocon_doris_sink("c4_doris_missing", DORIS_FE_QUERY_PORT, "odw_pc_c4_dmiss"),
    )
    doris_miss_exists = run_sql_doris(f"SHOW TABLES FROM {DORIS_DB} LIKE 'c4_doris_missing';", user=DORIS_USER, password=DORIS_PWD)
    results["doris_missing_qport9030"] = {
        "state": r_d_miss["state"],
        "table_created": bool(doris_miss_exists.strip()),
        "log_path": r_d_miss["tasks"][0]["log_path"],
    }

    # --- 4a-3: Doris Sink wrong query-port=19030 on existing table (verify query-port is actively used) ---
    r_d_badport = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4a3_doris_bad_qport19030", "c4a3_doris_bad_qport",
        hocon_doris_sink("c4_doris_existing", 19030, "odw_pc_c4_dbadp"),
    )
    results["doris_bad_qport19030"] = {
        "state": r_d_badport["state"],
        "log_path": r_d_badport["tasks"][0]["log_path"],
    }

    # --- 4b: Jdbc Sink (MySQL) schema_save_mode=ERROR_WHEN_SCHEMA_NOT_EXIST ---
    def hocon_mysql_sink(table, enable_upsert=False, pks=None):
        pk_line = f"    primary_keys = {json.dumps(pks)}\n" if pks else ""
        return f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c4_src_doris"
    doris.read.field = "id,val"
  }}
}}

sink {{
  Jdbc {{
    url = "jdbc:mysql://{MYSQL_HOST}:3306/{MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true"
    driver = "com.mysql.cj.jdbc.Driver"
    user = "{MYSQL_USER}"
    password = ${{ODW_DS_102_SYNC_PWD}}
    database = "{MYSQL_DB}"
    table = "{table}"
    generate_sink_sql = true
{pk_line}    enable_upsert = {"true" if enable_upsert else "false"}
    schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"
    data_save_mode = "APPEND_DATA"
    batch_size = 1000
  }}
}}
"""

    r_m_exist = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4b1_mysql_existing", "c4b1_mysql_existing",
        hocon_mysql_sink("c4_mysql_existing", enable_upsert=False),
    )
    mysql_exist_rows = run_sql_mysql(f"SELECT id, val FROM {MYSQL_DB}.c4_mysql_existing ORDER BY id;")
    results["mysql_existing"] = {
        "state": r_m_exist["state"],
        "rows": mysql_exist_rows,
        "log_path": r_m_exist["tasks"][0]["log_path"],
    }

    r_m_miss = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4b2_mysql_missing", "c4b2_mysql_missing",
        hocon_mysql_sink("c4_mysql_missing", enable_upsert=False),
    )
    mysql_miss_exists = run_sql_mysql(f"SHOW TABLES FROM {MYSQL_DB} LIKE 'c4_mysql_missing';")
    results["mysql_missing"] = {
        "state": r_m_miss["state"],
        "table_created": bool(mysql_miss_exists.strip()),
        "log_path": r_m_miss["tasks"][0]["log_path"],
    }

    # --- 4b (PG): Jdbc Sink (PG) schema_save_mode=ERROR_WHEN_SCHEMA_NOT_EXIST ---
    def hocon_pg_sink(table, enable_upsert=False, pks=None):
        pk_line = f"    primary_keys = {json.dumps(pks)}\n" if pks else ""
        return f"""env {{
  job.mode = "BATCH"
  parallelism = 1
}}

source {{
  Doris {{
    fenodes = "{DORIS_FE_HOST}:{DORIS_FE_HTTP_PORT}"
    username = "{DORIS_USER}"
    password = ${{ODW_DS_101_SYNC_PWD}}
    database = "{DORIS_DB}"
    table = "c4_src_doris"
    doris.read.field = "id,val"
  }}
}}

sink {{
  Jdbc {{
    url = "jdbc:postgresql://{PG_HOST}:5432/{PG_DB}"
    driver = "org.postgresql.Driver"
    user = "{PG_USER}"
    password = ${{ODW_DS_103_SYNC_PWD}}
    database = "{PG_DB}"
    table = "{PG_SCHEMA}.{table}"
    generate_sink_sql = true
{pk_line}    enable_upsert = {"true" if enable_upsert else "false"}
    schema_save_mode = "ERROR_WHEN_SCHEMA_NOT_EXIST"
    data_save_mode = "APPEND_DATA"
    batch_size = 1000
  }}
}}
"""

    r_p_exist = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4b3_pg_existing", "c4b3_pg_existing",
        hocon_pg_sink("c4_pg_existing", enable_upsert=False),
    )
    pg_exist_rows = run_sql_pg(f"SELECT id, val FROM {PG_SCHEMA}.c4_pg_existing ORDER BY id;")
    results["pg_existing"] = {
        "state": r_p_exist["state"],
        "rows": pg_exist_rows,
        "log_path": r_p_exist["tasks"][0]["log_path"],
    }

    r_p_miss = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4b4_pg_missing", "c4b4_pg_missing",
        hocon_pg_sink("c4_pg_missing", enable_upsert=False),
    )
    pg_miss_exists = run_sql_pg(
        f"SELECT tablename FROM pg_tables WHERE schemaname='{PG_SCHEMA}' AND tablename='c4_pg_missing';"
    )
    results["pg_missing"] = {
        "state": r_p_miss["state"],
        "table_created": bool(pg_miss_exists.strip()),
        "log_path": r_p_miss["tasks"][0]["log_path"],
    }

    # --- 4c: Jdbc Sink generate_sink_sql=true, enable_upsert=false rerun into PK table (MySQL & PG) ---
    r_m_pk1 = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4c1_mysql_plain_insert_run1", "c4c1_mysql_pk_run1",
        hocon_mysql_sink("c4_mysql_pk", enable_upsert=False),
    )
    mysql_pk_run1 = run_sql_mysql(f"SELECT id, val FROM {MYSQL_DB}.c4_mysql_pk ORDER BY id;")
    r_m_pk2 = execute_workflow(
        headers, project_code, r_m_pk1["wf_code"], "check4",
        "c4c2_mysql_plain_insert_run2_rerun",
    )
    mysql_pk_run2 = run_sql_mysql(f"SELECT id, val FROM {MYSQL_DB}.c4_mysql_pk ORDER BY id;")
    results["mysql_plain_insert_pk"] = {
        "run1_state": r_m_pk1["state"],
        "run1_rows": mysql_pk_run1,
        "run2_state": r_m_pk2["state"],
        "run2_rows": mysql_pk_run2,
        "run1_log": r_m_pk1["tasks"][0]["log_path"],
        "run2_log": r_m_pk2["tasks"][0]["log_path"],
    }

    r_p_pk1 = run_seatunnel_task(
        headers, project_code, env_code, "check4",
        "c4c3_pg_plain_insert_run1", "c4c3_pg_pk_run1",
        hocon_pg_sink("c4_pg_pk", enable_upsert=False),
    )
    pg_pk_run1 = run_sql_pg(f"SELECT id, val FROM {PG_SCHEMA}.c4_pg_pk ORDER BY id;")
    r_p_pk2 = execute_workflow(
        headers, project_code, r_p_pk1["wf_code"], "check4",
        "c4c4_pg_plain_insert_run2_rerun",
    )
    pg_pk_run2 = run_sql_pg(f"SELECT id, val FROM {PG_SCHEMA}.c4_pg_pk ORDER BY id;")
    results["pg_plain_insert_pk"] = {
        "run1_state": r_p_pk1["state"],
        "run1_rows": pg_pk_run1,
        "run2_state": r_p_pk2["state"],
        "run2_rows": pg_pk_run2,
        "run1_log": r_p_pk1["tasks"][0]["log_path"],
        "run2_log": r_p_pk2["tasks"][0]["log_path"],
    }

    print("\n=== CHECK 4 SUMMARY ===")
    print(json.dumps(results, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
