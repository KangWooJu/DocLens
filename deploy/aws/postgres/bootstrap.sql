-- First run only, on VM3: sudo -u postgres psql -X -f bootstrap.sql
-- Then set passwords in psql (never in files or shell history):
--   \password doclens_migrator, \password collector_app, \password scheduler_app, \password pipeline_app
-- Dropping and recreating a schema also drops its default privileges: re-run that schema's block.
-- Dropping schema pipeline also drops the vector extension inside it: the pipeline block recreates both.
\set ON_ERROR_STOP on
CREATE DATABASE doclens;
\c doclens
REVOKE ALL ON DATABASE doclens FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
CREATE ROLE doclens_migrator LOGIN;
GRANT CONNECT ON DATABASE doclens TO doclens_migrator;

-- collector
CREATE ROLE collector_app LOGIN;
GRANT CONNECT ON DATABASE doclens TO collector_app;
CREATE SCHEMA collector AUTHORIZATION doclens_migrator;
GRANT USAGE ON SCHEMA collector TO collector_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA collector
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO collector_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA collector
    GRANT USAGE, SELECT ON SEQUENCES TO collector_app;

-- scheduler
CREATE ROLE scheduler_app LOGIN;
GRANT CONNECT ON DATABASE doclens TO scheduler_app;
CREATE SCHEMA scheduler AUTHORIZATION doclens_migrator;
GRANT USAGE ON SCHEMA scheduler TO scheduler_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA scheduler
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO scheduler_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA scheduler
    GRANT USAGE, SELECT ON SEQUENCES TO scheduler_app;

-- pipeline
CREATE ROLE pipeline_app LOGIN;
GRANT CONNECT ON DATABASE doclens TO pipeline_app;
CREATE SCHEMA pipeline AUTHORIZATION doclens_migrator;
-- pgvector (package postgresql-17-pgvector) needs a superuser; the app sees schema pipeline only
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA pipeline;
GRANT USAGE ON SCHEMA pipeline TO pipeline_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA pipeline
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO pipeline_app;
ALTER DEFAULT PRIVILEGES FOR ROLE doclens_migrator IN SCHEMA pipeline
    GRANT USAGE, SELECT ON SEQUENCES TO pipeline_app;
