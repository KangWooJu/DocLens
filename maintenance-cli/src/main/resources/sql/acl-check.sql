-- Expected privileges from bootstrap.sql, ops-ro-grant.sql and the migrate REVOKE next to the actual ones
WITH roles (role) AS (
    VALUES ('doclens_migrator'), ('collector_app'), ('scheduler_app'), ('pipeline_app'), ('doclens_ops_ro')
),
relations AS (
    SELECT n.nspname AS schema_name, c.relname AS name, c.oid,
           CASE WHEN c.relkind = 'S' THEN 'sequence' ELSE 'table' END AS object_type
    FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname IN ('collector', 'scheduler', 'pipeline')
      AND c.relkind IN ('r', 'p', 'S')
),
checks AS (
    SELECT r.role, 'database' AS object_type, current_database()::text AS object, p.privilege,
           p.privilege = 'CONNECT' AS expected,
           has_database_privilege(r.role, current_database(), p.privilege) AS actual
    FROM roles r
    CROSS JOIN (VALUES ('CONNECT'), ('CREATE'), ('TEMPORARY')) p (privilege)
    UNION ALL
    SELECT r.role, 'schema', s.schema_name, p.privilege,
           CASE
               WHEN s.schema_name = 'public' THEN p.privilege = 'USAGE'
               WHEN r.role = 'doclens_migrator' THEN true
               WHEN r.role = 'doclens_ops_ro' THEN p.privilege = 'USAGE'
               ELSE p.privilege = 'USAGE' AND r.role = s.schema_name || '_app'
           END,
           has_schema_privilege(r.role, s.schema_name, p.privilege)
    FROM roles r
    CROSS JOIN (VALUES ('collector'), ('scheduler'), ('pipeline'), ('public')) s (schema_name)
    CROSS JOIN (VALUES ('USAGE'), ('CREATE')) p (privilege)
    UNION ALL
    SELECT r.role, 'table', t.schema_name || '.' || t.name, p.privilege,
           CASE
               WHEN r.role = 'doclens_migrator' THEN true
               WHEN r.role = 'doclens_ops_ro' THEN p.privilege = 'SELECT'
               WHEN r.role <> t.schema_name || '_app' THEN false
               WHEN t.name = 'flyway_schema_history' THEN p.privilege = 'SELECT'
               ELSE p.privilege <> 'TRUNCATE'
           END,
           has_table_privilege(r.role, t.oid, p.privilege)
    FROM roles r
    CROSS JOIN relations t
    CROSS JOIN (VALUES ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE')) p (privilege)
    WHERE t.object_type = 'table'
    UNION ALL
    SELECT r.role, 'sequence', t.schema_name || '.' || t.name, p.privilege,
           CASE
               WHEN r.role = 'doclens_migrator' THEN true
               WHEN r.role = t.schema_name || '_app' THEN p.privilege <> 'UPDATE'
               ELSE false
           END,
           has_sequence_privilege(r.role, t.oid, p.privilege)
    FROM roles r
    CROSS JOIN relations t
    CROSS JOIN (VALUES ('USAGE'), ('SELECT'), ('UPDATE')) p (privilege)
    WHERE t.object_type = 'sequence'
)
SELECT role, object_type, object, privilege, expected, actual
FROM checks
ORDER BY role COLLATE "C", object_type COLLATE "C", object COLLATE "C", privilege COLLATE "C"
