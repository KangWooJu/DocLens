-- Highest successful Flyway version of one schema, null without history rows
SELECT (xpath('/row/v/text()',
              query_to_xml(format('SELECT max(version::int) AS v FROM %I.flyway_schema_history WHERE success AND version IS NOT NULL',
                                  CAST(:schema AS text)), false, true, '')))[1]::text::bigint
