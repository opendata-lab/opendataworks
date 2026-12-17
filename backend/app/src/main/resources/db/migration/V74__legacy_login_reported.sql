-- The legacy login list is printed once to the startup log for the DBA; no page or API.
ALTER TABLE legacy_managed_login ADD reported TINYINT NOT NULL DEFAULT 0;
