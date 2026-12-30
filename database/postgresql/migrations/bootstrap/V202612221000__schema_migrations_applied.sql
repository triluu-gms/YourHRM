-- sys: the schema migrations applied to this database, for the application's start-up check (US-TECH-028).
--
-- The application compares these versions with the migrations it ships (classpath db/migration/<location>/, built
-- from database/postgresql/ddl + migrations) and refuses to start, or warns, when the database is behind
-- (vn.yourhrm.migration.SchemaVersionGuard). The Flyway history tables are readable only by their owner (SchemaMigrator
-- revokes every other grant), so the function is SECURITY DEFINER as yhrm_owner and returns version numbers only.
-- SchemaMigrator grants yhrm_owner SELECT on the history tables of the admin locations (bootstrap, publications);
-- a history table the owner cannot read is reported with readable = false.
-- A location without a history table returns no row: everything it ships is pending.
SET lock_timeout = '3s';
SET statement_timeout = '60s';
SET ROLE yhrm_owner;

CREATE OR REPLACE FUNCTION sys.schema_migrations_applied()
RETURNS TABLE (location text, version text, readable boolean)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  r record;
BEGIN
  FOR r IN SELECT v.loc, v.tbl FROM (VALUES
             ('bootstrap',    'public.flyway_history_bootstrap'),
             ('saas',         'saas.flyway_schema_history'),
             ('core',         'core.flyway_schema_history'),
             ('hr',           'hr.flyway_schema_history'),
             ('att',          'att.flyway_schema_history'),
             ('pay',          'pay.flyway_schema_history'),
             ('rec',          'rec.flyway_schema_history'),
             ('publications', 'public.flyway_history_publications')) AS v(loc, tbl) LOOP
    IF to_regclass(r.tbl) IS NULL THEN
      CONTINUE;
    ELSIF NOT has_table_privilege(r.tbl, 'SELECT') THEN
      location := r.loc;
      version := NULL;
      readable := false;
      RETURN NEXT;
    ELSE
      RETURN QUERY EXECUTE format(
        'SELECT %L::text, h.version::text, true FROM %s h WHERE h.success AND h.version IS NOT NULL', r.loc, r.tbl);
    END IF;
  END LOOP;
END
$$;

REVOKE ALL ON FUNCTION sys.schema_migrations_applied() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION sys.schema_migrations_applied() TO yhrm_app;
COMMENT ON FUNCTION sys.schema_migrations_applied() IS
  'US-TECH-028: successful versioned migrations per Flyway location (version numbers only), for the application '
  'start-up check that refuses a database behind the migrations shipped with the application';

RESET ROLE;
