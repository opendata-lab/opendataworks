CREATE DATABASE IF NOT EXISTS demo_biz DEFAULT CHARSET=utf8mb4;
CREATE DATABASE IF NOT EXISTS demo_app DEFAULT CHARSET=utf8mb4;

CREATE USER IF NOT EXISTS 'st_sync'@'%' IDENTIFIED BY 'st_sync_pwd';
GRANT SELECT ON demo_biz.* TO 'st_sync'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON demo_app.* TO 'st_sync'@'%';
FLUSH PRIVILEGES;

CREATE TABLE IF NOT EXISTS demo_biz.orders (
    order_id BIGINT PRIMARY KEY,
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    status VARCHAR(16) NOT NULL,
    updated_at DATETIME NOT NULL
);

INSERT INTO demo_biz.orders (order_id, biz_date, city, amount, status, updated_at) VALUES
    (1001, '2026-11-29', 'Beijing', 120.50, 'PAID', '2026-11-29 10:00:00'),
    (1002, '2026-11-29', 'Shanghai', 80.00, 'PAID', '2026-11-29 11:30:00'),
    (1003, '2026-11-30', 'Beijing', 200.00, 'PAID', '2026-11-30 09:15:00'),
    (1004, '2026-11-30', 'Beijing', 50.25, 'PAID', '2026-11-30 10:20:00'),
    (1005, '2026-11-30', 'Shanghai', 310.75, 'PAID', '2026-11-30 12:00:00')
ON DUPLICATE KEY UPDATE amount = VALUES(amount);

CREATE TABLE IF NOT EXISTS demo_app.ads_order_summary (
    biz_date VARCHAR(10) NOT NULL,
    city VARCHAR(32) NOT NULL,
    order_cnt BIGINT NOT NULL,
    total_amount DECIMAL(14, 2) NOT NULL,
    PRIMARY KEY (biz_date, city)
);
