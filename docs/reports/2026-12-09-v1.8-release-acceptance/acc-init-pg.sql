-- Database 1: odw_acc_rel_pgdb1 (created by POSTGRES_DB)
CREATE ROLE odw_acc_rel_pg_sync LOGIN PASSWORD 'RelPgSync2026!';

CREATE SCHEMA IF NOT EXISTS biz_schema;

CREATE TABLE IF NOT EXISTS biz_schema.pg_tz_events (
  event_id BIGINT PRIMARY KEY,
  biz_date VARCHAR(16) NOT NULL,
  event_name VARCHAR(64) NOT NULL,
  event_ts TIMESTAMP NOT NULL,
  event_tz TIMESTAMPTZ NOT NULL,
  amount NUMERIC(12,2) NOT NULL
);

INSERT INTO biz_schema.pg_tz_events (event_id, biz_date, event_name, event_ts, event_tz, amount) VALUES
  (3001, '2026-12-09', 'utc_instant', TIMESTAMP '2026-12-09 08:30:00', TIMESTAMPTZ '2026-12-09 08:30:00+00', 100.00),
  (3002, '2026-12-09', 'cst_offset',  TIMESTAMP '2026-12-09 07:45:00', TIMESTAMPTZ '2026-12-09 15:45:00+08', 250.50);

GRANT USAGE ON SCHEMA biz_schema TO odw_acc_rel_pg_sync;
GRANT SELECT ON ALL TABLES IN SCHEMA biz_schema TO odw_acc_rel_pg_sync;

-- Database 2 on the same PG instance (for Step 1 rejection & Step 3a multi-DB acceptance)
CREATE DATABASE odw_acc_rel_pgdb2 OWNER odw_acc_rel_pgadmin;
\connect odw_acc_rel_pgdb2
CREATE SCHEMA IF NOT EXISTS second_schema;
CREATE TABLE IF NOT EXISTS second_schema.pg_second_items (
  item_id BIGINT PRIMARY KEY,
  item_name VARCHAR(64) NOT NULL
);
INSERT INTO second_schema.pg_second_items (item_id, item_name) VALUES (1, 'alpha'), (2, 'beta');
GRANT USAGE ON SCHEMA second_schema TO odw_acc_rel_pg_sync;
GRANT SELECT ON ALL TABLES IN SCHEMA second_schema TO odw_acc_rel_pg_sync;
