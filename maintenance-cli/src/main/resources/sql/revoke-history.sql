-- History rows are written by doclens_migrator only; {schema} is one of the three fixed schema names
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON {schema}.flyway_schema_history FROM {schema}_app
