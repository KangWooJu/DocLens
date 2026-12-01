-- Restore drill comparison. Run on production and on the drill database as a superuser, then diff:
--   VM3:   sudo -u postgres psql -X -At -d doclens -f /opt/doclens/current/deploy/aws/drill-compare.sql
--   drill: docker exec -i doclens-drill psql -X -At -U postgres -d doclens < deploy/aws/drill-compare.sql
\set ON_ERROR_STOP on

-- Row count of every table in the three schemas
SELECT schemaname || '.' || tablename || ' rows '
       || (xpath('/row/n/text()',
                 query_to_xml(format('SELECT count(*) AS n FROM %I.%I', schemaname, tablename), false, true, '')))[1]::text
FROM pg_tables
WHERE schemaname IN ('collector', 'scheduler', 'pipeline')
ORDER BY schemaname, tablename;

-- Highest applied Flyway version per schema
SELECT 'collector flyway ' || coalesce(max(version::int)::text, 'none')
FROM collector.flyway_schema_history WHERE success AND version IS NOT NULL;
SELECT 'scheduler flyway ' || coalesce(max(version::int)::text, 'none')
FROM scheduler.flyway_schema_history WHERE success AND version IS NOT NULL;
SELECT 'pipeline flyway ' || coalesce(max(version::int)::text, 'none')
FROM pipeline.flyway_schema_history WHERE success AND version IS NOT NULL;

-- Highest publication number
SELECT 'pipeline max publication_sequence ' || coalesce(max(publication_sequence)::text, 'none')
FROM pipeline.builds;
