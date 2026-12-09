-- Experiment only (#194, Spring Batch arm of maintenance-cli status): role and schema for the Batch JobRepository.
-- Idempotent. Run as postgres after bootstrap.sql and ops-ro-grant.sql, before the first migrate that applies V900 and V901:
--   sudo -u postgres psql -X -d doclens -f ops-batch-grant.sql
-- Then set the password in psql (never in files or shell history): \password doclens_ops_batch
-- No default privileges in schema batch: V901 grants on the Batch tables and sequences, never on flyway_schema_history.
-- pg_hba.conf has no line for doclens_ops_batch; network logins need one.
\set ON_ERROR_STOP on
SELECT 'CREATE ROLE doclens_ops_batch LOGIN'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'doclens_ops_batch')
\gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO doclens_ops_batch', current_database())
\gexec

-- Batch repository schema, owned by the migrator like the other three
CREATE SCHEMA IF NOT EXISTS batch AUTHORIZATION doclens_migrator;
GRANT USAGE ON SCHEMA batch TO doclens_ops_batch;

-- Read access to the reported tables, as doclens_ops_ro has
GRANT USAGE ON SCHEMA collector, scheduler, pipeline TO doclens_ops_batch;
GRANT SELECT ON ALL TABLES IN SCHEMA collector, scheduler, pipeline TO doclens_ops_batch;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA collector, scheduler, pipeline
    GRANT SELECT ON TABLES TO doclens_ops_batch;
