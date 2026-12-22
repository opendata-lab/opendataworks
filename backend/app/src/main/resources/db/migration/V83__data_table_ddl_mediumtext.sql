-- 扩展 data_table.doris_ddl 为 MEDIUMTEXT，兜底超大宽表或复杂视图 DDL
ALTER TABLE `data_table`
    MODIFY COLUMN `doris_ddl` MEDIUMTEXT DEFAULT NULL COMMENT '生成的Doris DDL';
