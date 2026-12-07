CREATE SCHEMA IF NOT EXISTS biz_schema;
CREATE SCHEMA IF NOT EXISTS app_schema;

CREATE USER odw_acc_pg_sync WITH PASSWORD 'AccPgSync2026!';
GRANT USAGE ON SCHEMA biz_schema TO odw_acc_pg_sync;
GRANT USAGE ON SCHEMA app_schema TO odw_acc_pg_sync;

CREATE USER odw_acc_pg_meta WITH PASSWORD 'AccPgMeta2026!';
GRANT USAGE ON SCHEMA biz_schema TO odw_acc_pg_meta;
GRANT USAGE ON SCHEMA app_schema TO odw_acc_pg_meta;

CREATE TABLE biz_schema.pg_orders (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    amount NUMERIC(12, 2) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    created_tz TIMESTAMPTZ NOT NULL
);

INSERT INTO biz_schema.pg_orders (order_id, biz_date, region, amount, created_at, created_tz) VALUES
    (2001, '2026-11-29', 'East',  99.00, '2026-11-29 08:00:00', '2026-11-29 08:00:00+00'),
    (2002, '2026-11-30', 'East', 180.50, '2026-11-30 09:30:00', '2026-11-30 09:30:00+00'),
    (2003, '2026-11-30', 'East', 119.50, '2026-11-30 10:45:00', '2026-11-30 10:45:00+00'),
    (2004, '2026-11-30', 'West', 420.00, '2026-11-30 14:10:00', '2026-11-30 14:10:00+00'),
    (2005, '2026-12-06', 'North', 210.00, '2026-12-06 07:30:00', '2026-12-06 07:30:00+00');

CREATE TABLE app_schema.ads_pg_summary (
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount NUMERIC(14, 2) NOT NULL,
    PRIMARY KEY (biz_date, region)
);

CREATE TABLE app_schema.ads_pg_summary_ow (
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amt NUMERIC(14, 2) NOT NULL
);

GRANT SELECT ON ALL TABLES IN SCHEMA biz_schema TO odw_acc_pg_sync;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA app_schema TO odw_acc_pg_sync;
GRANT SELECT ON ALL TABLES IN SCHEMA biz_schema TO odw_acc_pg_meta;
GRANT SELECT ON ALL TABLES IN SCHEMA app_schema TO odw_acc_pg_meta;
