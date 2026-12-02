CREATE SCHEMA IF NOT EXISTS biz_schema;
CREATE SCHEMA IF NOT EXISTS app_schema;

CREATE USER st_pg_sync WITH PASSWORD 'st_pg_sync_pwd';
GRANT USAGE ON SCHEMA biz_schema TO st_pg_sync;
GRANT USAGE ON SCHEMA app_schema TO st_pg_sync;

CREATE TABLE biz_schema.pg_orders (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    amount NUMERIC(12, 2) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

INSERT INTO biz_schema.pg_orders (order_id, biz_date, region, amount, created_at) VALUES
    (2001, '2026-11-29', 'East', 99.00, '2026-11-29 08:00:00'),
    (2002, '2026-11-30', 'East', 180.50, '2026-11-30 09:30:00'),
    (2003, '2026-11-30', 'East', 119.50, '2026-11-30 10:45:00'),
    (2004, '2026-11-30', 'West', 420.00, '2026-11-30 14:10:00');

CREATE TABLE app_schema.ads_pg_summary (
    biz_date VARCHAR(10) NOT NULL,
    region VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount NUMERIC(14, 2) NOT NULL,
    PRIMARY KEY (biz_date, region)
);

GRANT SELECT ON ALL TABLES IN SCHEMA biz_schema TO st_pg_sync;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA app_schema TO st_pg_sync;
