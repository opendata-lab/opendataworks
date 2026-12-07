CREATE DATABASE IF NOT EXISTS odw_acc_biz DEFAULT CHARSET=utf8mb4;
CREATE DATABASE IF NOT EXISTS odw_acc_app DEFAULT CHARSET=utf8mb4;

CREATE USER IF NOT EXISTS 'odw_acc_mysql_sync'@'%' IDENTIFIED BY 'AccMysqlSync2026!';
GRANT SELECT ON odw_acc_biz.* TO 'odw_acc_mysql_sync'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON odw_acc_app.* TO 'odw_acc_mysql_sync'@'%';

CREATE USER IF NOT EXISTS 'odw_acc_mysql_meta'@'%' IDENTIFIED BY 'AccMysqlMeta2026!';
GRANT SELECT ON odw_acc_biz.* TO 'odw_acc_mysql_meta'@'%';
GRANT SELECT ON odw_acc_app.* TO 'odw_acc_mysql_meta'@'%';
FLUSH PRIVILEGES;

-- Source orders table with two biz_date slices (2026-11-29, 2026-11-30) and time columns
CREATE TABLE IF NOT EXISTS odw_acc_biz.orders (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    status VARCHAR(16) NOT NULL,
    updated_at DATETIME NOT NULL,
    created_ts TIMESTAMP NOT NULL
);

INSERT INTO odw_acc_biz.orders (order_id, biz_date, city, amount, status, updated_at, created_ts) VALUES
    (1001, '2026-11-29', 'Beijing',  120.50, 'PAID', '2026-11-29 10:00:00', '2026-11-29 10:00:00'),
    (1002, '2026-11-29', 'Shanghai',  80.00, 'PAID', '2026-11-29 11:30:00', '2026-11-29 11:30:00'),
    (1003, '2026-11-30', 'Beijing',  200.00, 'PAID', '2026-11-30 09:15:00', '2026-11-30 09:15:00'),
    (1004, '2026-11-30', 'Beijing',   50.25, 'PAID', '2026-11-30 10:20:00', '2026-11-30 10:20:00'),
    (1005, '2026-11-30', 'Shanghai', 310.75, 'PAID', '2026-11-30 12:00:00', '2026-11-30 12:00:00'),
    (1006, '2026-12-06', 'Beijing',  150.00, 'PAID', '2026-12-06 09:00:00', '2026-12-06 09:00:00'),
    (1007, '2026-12-06', 'Shanghai',  50.00, 'PAID', '2026-12-06 10:00:00', '2026-12-06 10:00:00')
ON DUPLICATE KEY UPDATE amount = VALUES(amount);

-- Source table for overwrite mid-write failure test (wider string amount so we can inject invalid DECIMAL)
CREATE TABLE IF NOT EXISTS odw_acc_biz.orders_ow_src (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(64) NOT NULL,
    amount_str VARCHAR(64) NOT NULL
);

INSERT INTO odw_acc_biz.orders_ow_src (order_id, biz_date, city, amount_str) VALUES
    (3001, '2026-11-29', 'Beijing',  '100.00'),
    (3002, '2026-11-29', 'Shanghai', '200.00'),
    (3003, '2026-11-30', 'Beijing',  '300.00'),
    (3004, '2026-11-30', 'Shanghai', '400.00')
ON DUPLICATE KEY UPDATE amount_str = VALUES(amount_str);

-- Source table for rename failure test
CREATE TABLE IF NOT EXISTS odw_acc_biz.orders_rename_src (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL
);

INSERT INTO odw_acc_biz.orders_rename_src (order_id, biz_date, city, amount) VALUES
    (4001, '2026-11-30', 'Shenzhen', 99.90)
ON DUPLICATE KEY UPDATE amount = VALUES(amount);

-- Target table for MySQL Upsert
CREATE TABLE IF NOT EXISTS odw_acc_app.ads_order_summary (
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount DECIMAL(14, 2) NOT NULL,
    PRIMARY KEY (biz_date, city)
);

-- Target table for MySQL Overwrite (with renamed output column total_amt to test FieldMapper + overwrite)
CREATE TABLE IF NOT EXISTS odw_acc_app.ads_order_summary_ow (
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amt DECIMAL(14, 2) NOT NULL
);

-- Target table for missing-target failure test (will be dropped after metadata sync)
CREATE TABLE IF NOT EXISTS odw_acc_app.ads_missing_target (
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount DECIMAL(14, 2) NOT NULL
);
