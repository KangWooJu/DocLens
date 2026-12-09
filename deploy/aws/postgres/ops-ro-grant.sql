-- Read-only operator role for maintenance-cli status, drill compare and check acl. Idempotent; bootstrap.sql is unchanged.
-- Run as postgres in every database the CLI reads: the production database after bootstrap.sql (before or after the
-- first migrate), and a drill database after its restore:
--   sudo -u postgres psql -X -d doclens -f ops-ro-grant.sql
-- Then set the password in psql (never in files or shell history): \password doclens_ops_ro
-- pg_hba.conf.template allows doclens_ops_ro over TLS from the VM3 private address only.
\set ON_ERROR_STOP on
SELECT 'CREATE ROLE doclens_ops_ro LOGIN'
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'doclens_ops_ro')
\gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO doclens_ops_ro', current_database())
\gexec

-- Tables that exist now, and tables doclens_migrator creates later (Flyway)
GRANT USAGE ON SCHEMA collector, scheduler, pipeline TO doclens_ops_ro;
GRANT SELECT ON ALL TABLES IN SCHEMA collector, scheduler, pipeline TO doclens_ops_ro;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA collector, scheduler, pipeline
    GRANT SELECT ON TABLES TO doclens_ops_ro;
