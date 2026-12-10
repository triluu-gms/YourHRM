package vn.yourhrm.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import vn.yourhrm.support.PostgresTestDatabase;

/**
 * The migration pipeline (ADR-0031, database/postgresql/migrations/README.md): the test database is built by
 * {@link SchemaMigrator}; a database loaded from ddl/ by psql (the docker initdb way) is upgraded with
 * {@code baselineExisting} and ends up with the same catalog.
 */
class SchemaMigrationIT {

    static final String SCHEMAS = "'saas','core','audit','hr','att','pay','rec','sys'";
    static final String LEGACY_DB = "yhrm_legacy";

    static PostgreSQLContainer pg;

    @BeforeAll
    static void start() {
        pg = PostgresTestDatabase.container();
    }

    static String url(String db) {
        return pg.getJdbcUrl().replaceFirst("/" + pg.getDatabaseName() + "(\\?|$)", "/" + db + "$1");
    }

    static JdbcTemplate admin(String db) {
        return new JdbcTemplate(new DriverManagerDataSource(url(db), pg.getUsername(), pg.getPassword()));
    }

    static SchemaMigrator migrator(String db, boolean baselineExisting) {
        return new SchemaMigrator(new SchemaMigrator.Credentials(url(db), pg.getUsername(), pg.getPassword()),
                new SchemaMigrator.Credentials(url(db), PostgresTestDatabase.MIGRATOR_ROLE,
                        PostgresTestDatabase.MIGRATOR_PASSWORD),
                baselineExisting);
    }

    @Test
    void the_test_database_is_at_the_latest_migration_of_every_location() {
        JdbcTemplate db = admin(pg.getDatabaseName());
        for (SchemaMigrator.Location l : SchemaMigrator.LOCATIONS) {
            List<Map<String, Object>> rows = db.queryForList(
                    "select version, success from " + l.history() + " where version is not null order by installed_rank");
            assertThat(rows).as(l.name()).isNotEmpty();
            assertThat(rows).as(l.name()).allMatch(r -> Boolean.TRUE.equals(r.get("success")));
            assertThat(rows.getFirst().get("version")).as(l.name() + " starts at the baseline").isIn("0", "1");
        }
        assertThat(db.queryForList("select version from hr.flyway_schema_history", String.class))
                .contains("1", "202612071200");
    }

    @Test
    void a_second_run_applies_nothing() {
        assertThat(migrator(pg.getDatabaseName(), false).migrate())
                .allSatisfy(a -> assertThat(a.migrationsExecuted()).as(a.location()).isZero());
    }

    @Test
    void every_object_of_the_module_schemas_is_owned_by_yhrm_owner() {
        List<String> notOwned = admin(pg.getDatabaseName()).queryForList("""
                select n.nspname || '.' || c.relname || ' owned by ' || pg_get_userbyid(c.relowner)
                  from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname in (%s) and c.relkind in ('r','p','v','m','S','i','I')
                   and pg_get_userbyid(c.relowner) <> 'yhrm_owner'
                """.formatted(SCHEMAS), String.class);
        assertThat(notOwned).isEmpty();
    }

    @Test
    void the_history_tables_break_no_grant_rule() {
        JdbcTemplate db = admin(pg.getDatabaseName());
        assertThat(db.queryForObject("select count(*) from sys.cross_schema_grant_violations()", Integer.class)).isZero();
        assertThat(db.queryForList("""
                select table_schema || '.' || table_name || ':' || grantee from information_schema.role_table_grants
                 where table_name like 'flyway%' and grantee not in ('yhrm_owner', current_user)
                """, String.class)).isEmpty();
    }

    @Test
    void hr_contract_has_the_job_title_and_probation_pay_terms() {
        JdbcTemplate db = admin(pg.getDatabaseName());
        assertThat(db.queryForList("""
                select attname from pg_attribute where attrelid = 'hr.contract'::regclass and attnum > 0
                   and not attisdropped and attname in ('job_title_id','probation_pay_pct')
                """, String.class)).containsExactlyInAnyOrder("job_title_id", "probation_pay_pct");
        assertThat(db.queryForObject("""
                select convalidated from pg_constraint
                 where conrelid = 'hr.contract'::regclass and conname = 'contract_probation_pay_ck'
                """, Boolean.class)).isTrue();
    }

    /** BR-PPL-051 (decision PPL-Q1): generated salary versions and the early probation end. */
    @Test
    void hr_salary_record_knows_its_probation_origin() {
        JdbcTemplate db = admin(pg.getDatabaseName());
        assertThat(db.queryForList("""
                select attname from pg_attribute where attrelid = 'hr.salary_record'::regclass and attnum > 0
                   and not attisdropped and attname in ('auto_origin','origin_contract_id')
                """, String.class)).containsExactlyInAnyOrder("auto_origin", "origin_contract_id");
        assertThat(db.queryForList("""
                select conname from pg_constraint where convalidated
                   and conname in ('salary_record_auto_origin_ck','salary_record_origin_contract_fk',
                                   'contract_probation_ended_on_ck')
                """, String.class)).containsExactlyInAnyOrder("salary_record_auto_origin_ck",
                "salary_record_origin_contract_fk", "contract_probation_ended_on_ck");
    }

    @Test
    void hr_assignment_has_the_temporary_transfer_consent() {
        JdbcTemplate db = admin(pg.getDatabaseName());
        assertThat(db.queryForList("""
                select attname from pg_attribute where attrelid = 'hr.assignment'::regclass and attnum > 0
                   and not attisdropped and attname = 'consent_document_id'
                """, String.class)).containsExactly("consent_document_id");
        assertThat(db.queryForObject("""
                select convalidated from pg_constraint
                 where conrelid = 'hr.assignment'::regclass and conname = 'assignment_consent_type_ck'
                """, Boolean.class)).isTrue();
    }

    @Test
    void a_database_loaded_from_ddl_by_psql_is_baselined_and_upgraded_to_the_same_catalog() throws Exception {
        admin(pg.getDatabaseName()).execute("drop database if exists " + LEGACY_DB);
        admin(pg.getDatabaseName()).execute("create database " + LEGACY_DB);
        for (String f : List.of("000_extensions_roles", "001_saas", "002_core", "003_hr", "004_att", "005_pay",
                "006_rec", "007_publications")) {
            PostgresTestDatabase.psqlOn(pg, LEGACY_DB, "-f", "/yhrm-ddl/" + f + ".sql");
        }

        assertThatThrownBy(() -> migrator(LEGACY_DB, false).migrate())
                .hasMessageContaining("baselineExisting");

        List<SchemaMigrator.Applied> applied = migrator(LEGACY_DB, true).migrate();
        assertThat(applied).allSatisfy(a -> assertThat(a.baselinedAt()).as(a.location()).isEqualTo("1"));
        assertThat(applied).filteredOn(a -> a.location().equals("hr"))
                .singleElement().satisfies(a -> assertThat(a.migrationsExecuted()).isEqualTo(hrMigrations()));
        JdbcTemplate legacyDb = admin(LEGACY_DB);
        for (SchemaMigrator.Location l : SchemaMigrator.LOCATIONS) {
            assertThat(legacyDb.queryForList("select type from " + l.history() + " where version = '1'", String.class))
                    .as(l.name() + ": V1 is a baseline marker, not re-executed").containsExactly("BASELINE");
        }

        List<String> fresh = catalog(admin(pg.getDatabaseName()));
        List<String> legacy = catalog(admin(LEGACY_DB));
        assertThat(legacy).as("psql baseline + migrations == Flyway from scratch").containsExactlyElementsOf(fresh);
    }

    /** Versioned hr migrations after the baseline (every file under db/migration/hr except V1__baseline). */
    static int hrMigrations() {
        try {
            return (int) java.util.Arrays.stream(new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                            .getResources("classpath:db/migration/hr/V*__*.sql"))
                    .map(org.springframework.core.io.Resource::getFilename)
                    .filter(n -> n != null && !n.startsWith("V1__"))
                    .count();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Columns (without their position), constraints, indexes, policies, functions, comments, grants, publications. */
    static List<String> catalog(JdbcTemplate db) {
        String from = "from pg_class c join pg_namespace n on n.oid = c.relnamespace ";
        String where = " where n.nspname in (" + SCHEMAS + ") and not c.relispartition and c.relname not like 'flyway%'";
        String sql = String.join("\nunion all\n",
                "select 'col ' || n.nspname || '.' || c.relname || '.' || a.attname || ' '"
                        + " || format_type(a.atttypid, a.atttypmod) || ' notnull=' || a.attnotnull"
                        + " || ' default=' || coalesce(pg_get_expr(d.adbin, d.adrelid), '')"
                        + " || ' comment=' || coalesce(col_description(c.oid, a.attnum), '') " + from
                        + "join pg_attribute a on a.attrelid = c.oid and a.attnum > 0 and not a.attisdropped "
                        + "left join pg_attrdef d on d.adrelid = c.oid and d.adnum = a.attnum" + where,
                "select 'con ' || n.nspname || '.' || c.relname || ' ' || k.conname || ' '"
                        + " || pg_get_constraintdef(k.oid) || ' valid=' || k.convalidated " + from
                        + "join pg_constraint k on k.conrelid = c.oid" + where,
                "select 'idx ' || pg_get_indexdef(i.indexrelid) " + from + "join pg_index i on i.indrelid = c.oid" + where,
                "select 'acl ' || n.nspname || '.' || c.relname || ' ' || coalesce(c.relacl::text, '') || ' rls='"
                        + " || c.relrowsecurity || '/' || c.relforcerowsecurity " + from + where,
                "select 'pol ' || schemaname || '.' || tablename || ' ' || policyname || ' ' || cmd || ' '"
                        + " || array_to_string(roles, ',') || ' ' || coalesce(qual, '') || ' ' || coalesce(with_check, '')"
                        + " from pg_policies where schemaname in (" + SCHEMAS + ")",
                "select 'fn ' || p.oid::regprocedure::text || ' ' || md5(p.prosrc) || ' ' || coalesce(p.proacl::text, '')"
                        + " from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname in (" + SCHEMAS + ")",
                "select 'pub ' || pubname || ' ' || schemaname || '.' || tablename || ' ' || coalesce(attnames::text, '')"
                        + " from pg_publication_tables")
                + "\norder by 1";
        return db.queryForList(sql, String.class);
    }
}
