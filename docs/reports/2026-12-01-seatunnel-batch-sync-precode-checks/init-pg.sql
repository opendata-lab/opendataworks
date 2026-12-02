CREATE SCHEMA IF NOT EXISTS odw_pc_pg_schema;

CREATE USER odw_pc_pg_sync WITH PASSWORD 'PcPgSync5n3z';
GRANT USAGE ON SCHEMA odw_pc_pg_schema TO odw_pc_pg_sync;
ALTER DEFAULT PRIVILEGES IN SCHEMA odw_pc_pg_schema
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO odw_pc_pg_sync;
