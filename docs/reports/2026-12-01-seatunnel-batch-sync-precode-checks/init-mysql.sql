CREATE DATABASE IF NOT EXISTS odw_pc_mysql_db DEFAULT CHARSET=utf8mb4;

CREATE USER IF NOT EXISTS 'odw_pc_mysql_sync'@'%' IDENTIFIED BY 'PcMysqlSync4m9x';
GRANT SELECT, INSERT, UPDATE, DELETE ON odw_pc_mysql_db.* TO 'odw_pc_mysql_sync'@'%';
FLUSH PRIVILEGES;
