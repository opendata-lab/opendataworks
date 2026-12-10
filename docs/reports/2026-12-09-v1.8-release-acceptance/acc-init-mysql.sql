CREATE DATABASE IF NOT EXISTS `odw_acc_rel_mysqldb` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

CREATE USER IF NOT EXISTS 'odw_acc_rel_meta'@'%' IDENTIFIED WITH mysql_native_password BY 'RelMysqlMeta2026!';
GRANT ALL PRIVILEGES ON `odw_acc_rel_mysqldb`.* TO 'odw_acc_rel_meta'@'%';

CREATE USER IF NOT EXISTS 'odw_acc_rel_sync'@'%' IDENTIFIED WITH mysql_native_password BY 'RelMysqlSync2026!';
GRANT SELECT, INSERT, UPDATE, DELETE ON `odw_acc_rel_mysqldb`.* TO 'odw_acc_rel_sync'@'%';
FLUSH PRIVILEGES;

USE `odw_acc_rel_mysqldb`;

CREATE TABLE IF NOT EXISTS `orders` (
  `order_id` BIGINT NOT NULL,
  `biz_date` VARCHAR(16) NOT NULL,
  `city` VARCHAR(64) NOT NULL,
  `amount` DECIMAL(12,2) NOT NULL,
  `created_at` DATETIME NOT NULL,
  PRIMARY KEY (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO `orders` (`order_id`, `biz_date`, `city`, `amount`, `created_at`) VALUES
  (1001, '2026-12-09', 'Shanghai', 120.50, '2026-12-09 08:00:00'),
  (1002, '2026-12-09', 'Beijing', 280.00, '2026-12-09 09:30:00');
