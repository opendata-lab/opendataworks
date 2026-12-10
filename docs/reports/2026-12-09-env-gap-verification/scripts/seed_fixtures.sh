#!/usr/bin/env bash
set -euo pipefail

# Seed prefixed Doris 2.0.15 fixtures on shared odw-acc-env-doris-fe (127.0.0.1:9030)
docker exec -i odw-acc-env-doris-fe mysql -h 127.0.0.1 -P 9030 -uroot <<'SQL'
CREATE DATABASE IF NOT EXISTS odw_acc_env_db;
USE odw_acc_env_db;

DROP VIEW IF EXISTS odw_acc_env_orders_v;
DROP TABLE IF EXISTS odw_acc_env_orders;
DROP TABLE IF EXISTS odw_acc_env_secret;

CREATE TABLE odw_acc_env_orders (
  order_id BIGINT NOT NULL COMMENT '订单ID',
  biz_date DATE NOT NULL COMMENT '业务日期',
  customer_name VARCHAR(64) COMMENT '客户名称',
  amount DECIMAL(12,2) COMMENT '金额',
  region VARCHAR(32) COMMENT '大区'
)
DUPLICATE KEY(order_id, biz_date)
COMMENT '环境缺口验收订单表'
PARTITION BY RANGE(biz_date) (
  PARTITION p20261201 VALUES [('2026-12-01'), ('2026-12-02')),
  PARTITION p20261202 VALUES [('2026-12-02'), ('2026-12-03'))
)
DISTRIBUTED BY HASH(order_id) BUCKETS 1
PROPERTIES ("replication_num" = "1");

INSERT INTO odw_acc_env_orders VALUES
  (1001, '2026-12-01', 'Alice', 120.50, 'east'),
  (1002, '2026-12-01', 'Bob', 250.00, 'west'),
  (1003, '2026-12-02', 'Carol', 380.25, 'north');

CREATE TABLE odw_acc_env_secret (
  secret_id BIGINT NOT NULL COMMENT '机密ID',
  secret_code VARCHAR(64) COMMENT '机密编码'
)
DUPLICATE KEY(secret_id)
COMMENT '环境缺口验收无权表'
DISTRIBUTED BY HASH(secret_id) BUCKETS 1
PROPERTIES ("replication_num" = "1");

INSERT INTO odw_acc_env_secret VALUES (1, 'TOP-SECRET-999');

CREATE VIEW odw_acc_env_orders_v AS
SELECT order_id, biz_date, region, amount FROM odw_acc_env_db.odw_acc_env_orders;

-- Create a prefixed DBA user for permission management connection so root is not touched directly
CREATE USER IF NOT EXISTS 'odw_acc_env_dba'@'%' IDENTIFIED BY 'OdwAccEnvDba!123';
GRANT ADMIN_PRIV ON *.*.* TO 'odw_acc_env_dba'@'%';
SQL

echo "Doris fixtures seeded."

# Seed prefixed PostgreSQL 16 fixtures on odw-acc-env-pg
docker exec -i odw-acc-env-pg psql -U postgres -d odw_acc_env_db -v ON_ERROR_STOP=1 <<'SQL'
DROP SCHEMA IF EXISTS odw_acc_env_s1 CASCADE;
CREATE SCHEMA odw_acc_env_s1;

CREATE TABLE odw_acc_env_s1.odw_acc_env_items (
  item_id BIGINT PRIMARY KEY,
  item_name VARCHAR(64) NOT NULL,
  price NUMERIC(12,2) NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO odw_acc_env_s1.odw_acc_env_items (item_id, item_name, price) VALUES
  (1, 'Widget Alpha', 19.90),
  (2, 'Widget Beta', 49.50),
  (3, 'Widget Gamma', 120.00);

CREATE TABLE odw_acc_env_s1.odw_acc_env_audit (
  audit_id BIGINT PRIMARY KEY,
  secret_note VARCHAR(128) NOT NULL
);

INSERT INTO odw_acc_env_s1.odw_acc_env_audit (audit_id, secret_note) VALUES
  (1, 'PG-RESTRICTED-AUDIT');

CREATE VIEW odw_acc_env_s1.odw_acc_env_items_v AS
SELECT item_id, item_name, price FROM odw_acc_env_s1.odw_acc_env_items;
SQL

echo "PostgreSQL fixtures seeded."
