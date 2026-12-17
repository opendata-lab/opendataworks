-- Retain endpoint identity for legacy_managed_login, never its credentials.
UPDATE doris_cluster SET password = '', connection_options = NULL WHERE deleted = 1;

-- Legacy query labels cannot establish who ran the SQL.
ALTER TABLE inspection_issue ADD COLUMN execution_user VARCHAR(255) NULL;
