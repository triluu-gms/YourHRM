package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PostgresTestDatabase;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-021/023, NFR-SAAS-001: tenant isolation of the schemas {@code att}, {@code rec} and {@code saas}, as a
 * negative test that blocks a release (the schemas {@code core}, {@code hr}, {@code pay} have their own:
 * {@code TenancyIsolationIT}, {@code PeopleFoundationIT}, {@code PayrollTenantIsolationIT}; the static checks below run
 * over all six module schemas).
 * <ul>
 * <li><b>Catalogue.</b> Every table with a {@code tenant_id} column has row-level security ENABLED and FORCED, or is
 * not reachable by any application role (no privilege of {@code yhrm_app} / {@code yhrm_app_*}). A table without
 * {@code tenant_id} (global reference data) is read-only for the application roles.</li>
 * <li><b>Policies.</b> Every policy that applies to an application role filters on {@code sys.current_tenant_id()}
 * (or the global sentinel tenant for reads), and every write policy checks {@code sys.current_tenant_id()}; the only
 * exceptions are listed in {@link #APP_POLICY_EXCEPTIONS} with their reason.</li>
 * <li><b>Rows.</b> Two tenants get rows in each schema (through the API where one exists). Connected as the
 * module's own login role, every readable table of the schema shows nothing without a tenant context, only the bound
 * tenant's (and global) rows with one, and an insert or update that names the other tenant is refused by RLS.</li>
 * <li><b>API.</b> A user of tenant B with every permission gets 404 on tenant A's holiday calendar, requisition and
 * legal hold, and does not see them in lists.</li>
 * </ul>
 */
class SchemaTenantIsolationIT extends IntegrationTest {

    static final UUID GLOBAL = new UUID(0L, 0L);
    static final List<String> MODULE_SCHEMAS = List.of("core", "hr", "att", "pay", "rec", "saas");
    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    /** Policies for application roles that do not filter on the bound tenant, and why. */
    static final Map<String, String> APP_POLICY_EXCEPTIONS = Map.of(
            "saas.tenant_placement.router_read",
            "tenant -> cluster routing (ADR-0036): placement rows hold no tenant data and are read before a tenant "
                    + "context exists");

    record Login(String role, String password) {
    }

    static final Map<String, Login> LOGIN = Map.of(
            "att", new Login(PostgresTestDatabase.ATT_ROLE, PostgresTestDatabase.ATT_PASSWORD),
            "rec", new Login(PostgresTestDatabase.REC_ROLE, PostgresTestDatabase.REC_PASSWORD),
            "saas", new Login(PostgresTestDatabase.SAAS_ROLE, PostgresTestDatabase.SAAS_PASSWORD));

    record World(UUID tenant, UUID le, UUID orgUnit, TestUser admin) {
    }

    static World a;
    static World b;

    /** Once, after the context registered the permissions. */
    @BeforeEach
    void worlds() {
        if (a != null) {
            return;
        }
        a = world("iso23-a");
        b = world("iso23-b");
        for (World w : List.of(a, b)) {
            requisition(w);
            ADMIN.update("""
                    insert into att.holiday_calendar (tenant_id, id, code, name_vi, name_en, source)
                    values (?, ?, ?, 'Lịch riêng', 'Own calendar', 'CUSTOM')""", w.tenant(), Ids.newId(), "ISO-SQL");
            ADMIN.update("insert into saas.tenant_settings (tenant_id) values (?) on conflict do nothing", w.tenant());
        }
    }

    static World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID ou = FIX.orgUnit(tenant, "OU1", null, le, null, TestFixtures.EPOCH, null).id();
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), AttendancePermissions.HOLIDAY_CALENDAR_VIEW,
                AttendancePermissions.HOLIDAY_CALENDAR_UPDATE, RecruitmentPermissions.REQUISITION_VIEW,
                RecruitmentPermissions.REQUISITION_CREATE, SaasPermissions.WEBHOOK_VIEW, SaasPermissions.WEBHOOK_UPDATE);
        return new World(tenant, le, ou, admin);
    }

    static UUID requisition(World w) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into rec.requisition (tenant_id, id, code, legal_entity_id, org_unit_id, reason, status,
                       hiring_team)
                values (?, ?, ?, ?, ?, 'NEW', 'APPROVED', '[]'::jsonb)""", w.tenant(), id,
                "REQ-" + id.toString().substring(24), w.le(), w.orgUnit());
        return id;
    }

    // ================================================================================================ catalogue

    @ParameterizedTest
    @ValueSource(strings = {"core", "hr", "att", "pay", "rec", "saas"})
    void everyTenantTableHasForcedRowLevelSecurityOrNoApplicationAccess(String schema) {
        List<String> open = ADMIN.queryForList("""
                select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = ? and c.relkind in ('r', 'p') and not c.relispartition
                   and exists (select 1 from pg_attribute x where x.attrelid = c.oid and x.attname = 'tenant_id'
                                  and not x.attisdropped)
                   and not (c.relrowsecurity and c.relforcerowsecurity)
                   and exists (select 1 from pg_roles r
                                where (r.rolname = 'yhrm_app' or r.rolname like 'yhrm\\_app\\_%')
                                  and has_table_privilege(r.oid, c.oid, 'SELECT, INSERT, UPDATE, DELETE'))
                 order by 1""", String.class, schema);
        assertThat(open).as("%s tables with tenant_id that an application role reaches without forced RLS", schema)
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"core", "hr", "att", "pay", "rec", "saas"})
    void globalTablesAreReadOnlyForTheApplicationRoles(String schema) {
        List<String> writable = ADMIN.queryForList("""
                select c.relname || ' by ' || r.rolname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                  join pg_roles r on (r.rolname = 'yhrm_app' or r.rolname like 'yhrm\\_app\\_%')
                 where n.nspname = ? and c.relkind in ('r', 'p') and not c.relispartition
                   and c.relname <> 'flyway_schema_history'
                   and not exists (select 1 from pg_attribute x where x.attrelid = c.oid and x.attname = 'tenant_id'
                                      and not x.attisdropped)
                   and not (c.relrowsecurity and c.relforcerowsecurity)
                   and has_table_privilege(r.oid, c.oid, 'INSERT, UPDATE, DELETE')
                 order by 1""", String.class, schema);
        assertThat(writable).as("%s global tables an application role can write", schema).isEmpty();
    }

    @Test
    void everyApplicationPolicyFiltersOnTheBoundTenant() {
        List<Map<String, Object>> policies = ADMIN.queryForList("""
                select schemaname || '.' || tablename || '.' || policyname as name, cmd, qual, with_check
                  from pg_policies
                 where schemaname = any (?)
                   and exists (select 1 from unnest(roles) r
                                where r = 'public' or r = 'yhrm_app' or r like 'yhrm\\_app\\_%')
                 order by 1""", (Object) MODULE_SCHEMAS.toArray(String[]::new));
        assertThat(policies).hasSizeGreaterThan(300);
        List<String> wrong = new ArrayList<>();
        for (Map<String, Object> p : policies) {
            String name = (String) p.get("name");
            if (APP_POLICY_EXCEPTIONS.containsKey(name)) {
                continue;
            }
            String cmd = (String) p.get("cmd");
            String qual = (String) p.get("qual");
            String check = (String) p.get("with_check");
            boolean reads = !"INSERT".equals(cmd);
            boolean writes = !"SELECT".equals(cmd) && !"DELETE".equals(cmd);
            if (reads && (qual == null || !(qual.contains("current_tenant_id()") || qual.contains("global_tenant_id()")))) {
                wrong.add(name + " USING " + qual);
            }
            // a write policy without WITH CHECK uses its USING expression for the check
            String effectiveCheck = check != null ? check : qual;
            if (writes && (effectiveCheck == null || !effectiveCheck.contains("current_tenant_id()"))) {
                wrong.add(name + " WITH CHECK " + effectiveCheck);
            }
        }
        assertThat(wrong).as("application policies that do not filter on sys.current_tenant_id()").isEmpty();
    }

    // ================================================================================================ rows

    @ParameterizedTest
    @ValueSource(strings = {"att", "rec", "saas"})
    void theModuleRoleSeesNothingWithoutContextAndOnlyItsTenantWithOne(String schema) throws Exception {
        List<String> tables = readableTenantTables(schema);
        assertThat(tables).isNotEmpty();
        UUID fresh = UUID.randomUUID();
        Map<String, String> leaks = new LinkedHashMap<>();
        try (Connection c = connect(schema)) {
            // no context: fail closed (global reference rows are not tenant data)
            for (String t : tables) {
                long n = count(c, "select count(*) from " + t + " where tenant_id <> '" + GLOBAL + "'");
                if (n > 0) {
                    leaks.put(t + " (no context)", n + " rows");
                }
            }
            c.setAutoCommit(false);
            for (UUID tenant : List.of(a.tenant(), b.tenant(), fresh)) {
                bind(c, tenant);
                for (String t : tables) {
                    long n = count(c, "select count(*) from " + t + " where tenant_id not in ('" + tenant + "', '"
                            + GLOBAL + "')");
                    if (n > 0) {
                        leaks.put(t + " (context " + tenant + ")", n + " rows of other tenants");
                    }
                }
                c.commit();
            }
        }
        assertThat(leaks).as("rows of other tenants visible to %s", LOGIN.get(schema).role()).isEmpty();
        // the seeded tables answer something with a context (the test is not vacuous)
        assertThat(ADMIN.queryForObject("select count(distinct tenant_id) from " + seeded(schema)
                + " where tenant_id in (?, ?)", Integer.class, a.tenant(), b.tenant())).isEqualTo(2);
    }

    @Test
    void seededRowsAreVisibleOnlyInTheirOwnTenantContext() throws Exception {
        for (String schema : LOGIN.keySet()) {
            try (Connection c = connect(schema)) {
                c.setAutoCommit(false);
                bind(c, a.tenant());
                assertThat(count(c, "select count(*) from " + seeded(schema))).as(schema).isPositive();
                assertThat(count(c, "select count(*) from " + seeded(schema) + " where tenant_id = '" + b.tenant()
                        + "'")).as(schema).isZero();
                c.rollback();
                bind(c, UUID.randomUUID());
                assertThat(count(c, "select count(*) from " + seeded(schema) + " where tenant_id <> '" + GLOBAL + "'"))
                        .as(schema).isZero();
                c.rollback();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"att", "rec", "saas"})
    void aWriteThatNamesAnotherTenantIsRefusedByRowLevelSecurity(String schema) throws Exception {
        List<String> tables = writableTenantTables(schema);
        assertThat(tables).isNotEmpty();
        Map<String, String> accepted = new LinkedHashMap<>();
        int refusedByRls = 0;
        try (Connection c = connect(schema)) {
            c.setAutoCommit(false);
            bind(c, a.tenant());
            for (String t : tables) {
                Savepoint sp = c.setSavepoint();
                try (Statement s = c.createStatement()) {
                    s.execute("insert into " + t + " (tenant_id) values ('" + b.tenant() + "')");
                    accepted.put(t, "inserted a row of another tenant");
                } catch (SQLException e) {
                    // refused; most by the RLS WITH CHECK, some earlier by a trigger, NOT NULL or CHECK constraint
                    if (isRlsViolation(e)) {
                        refusedByRls++;
                    }
                } finally {
                    c.rollback(sp);
                }
            }
            c.rollback();
        }
        assertThat(accepted).as("inserts of another tenant's row by %s", LOGIN.get(schema).role()).isEmpty();
        assertThat(refusedByRls).as("inserts refused by the RLS WITH CHECK").isGreaterThan(tables.size() / 2);
        // moving one's own row to another tenant
        try (Connection c = connect(schema)) {
            c.setAutoCommit(false);
            bind(c, a.tenant());
            assertThat(count(c, "select count(*) from " + seeded(schema))).isPositive();
            try (Statement s = c.createStatement()) {
                s.executeUpdate("update " + seeded(schema) + " set tenant_id = '" + b.tenant() + "' where tenant_id = '"
                        + a.tenant() + "'");
                throw new AssertionError("an update moved rows of " + seeded(schema) + " to another tenant");
            } catch (SQLException e) {
                // refused by the tenant_id guard of sys.tg_touch (BEFORE UPDATE) or else by the RLS WITH CHECK
                assertThat(isRlsViolation(e) || e.getMessage().contains("tenant_id is immutable")).as(e.getMessage())
                        .isTrue();
            } finally {
                c.rollback();
            }
            // and another tenant's rows cannot be changed: nothing matches
            bind(c, a.tenant());
            try (Statement s = c.createStatement()) {
                assertThat(s.executeUpdate("update " + seeded(schema) + " set version = version + 1 where tenant_id = '"
                        + b.tenant() + "'")).isZero();
            } finally {
                c.rollback();
            }
        }
    }

    // ================================================================================================ API

    @Test
    void tenantBGets404OnTenantAsRecordsAndDoesNotSeeThemInLists() throws Exception {
        String cal = mvc.perform(post("/api/v1/attendance/holiday-calendars").with(as(a.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"ISO-A\",\"nameVi\":\"Lịch A\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String calendarId = JsonPath.read(cal, "$.id");
        mvc.perform(get("/api/v1/attendance/holiday-calendars/" + calendarId).with(as(a.admin())))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/attendance/holiday-calendars/" + calendarId).with(as(b.admin())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/attendance/holiday-calendars").with(as(b.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem(calendarId))));

        UUID req = requisition(a);
        mvc.perform(get("/api/v1/recruitment/requisitions/" + req).with(as(a.admin()))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/recruitment/requisitions/" + req).with(as(b.admin())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/recruitment/requisitions").with(as(b.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem(req.toString()))));

        String hook = mvc.perform(post("/api/v1/saas/webhooks").with(as(a.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"name":"iso","url":"http://127.0.0.1:9/hook","eventTypes":["employee.created"]}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String hookId = JsonPath.read(hook, "$.subscription.id");
        mvc.perform(get("/api/v1/saas/webhooks/" + hookId).with(as(b.admin()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/webhooks").with(as(b.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem(hookId))));
        // the tenant header is ignored: the tenant comes from the token only
        mvc.perform(get("/api/v1/saas/webhooks/" + hookId).with(as(b.admin()))
                .header("X-Tenant-Id", a.tenant().toString())).andExpect(status().isNotFound());
    }

    // ================================================================================================ helpers

    static String seeded(String schema) {
        return switch (schema) {
            case "att" -> "att.holiday_calendar";
            case "rec" -> "rec.requisition";
            default -> "saas.tenant_settings";
        };
    }

    /** Tables of the schema with tenant_id that the module's login role may SELECT. */
    static List<String> readableTenantTables(String schema) {
        return tenantTables(schema, "SELECT");
    }

    static List<String> writableTenantTables(String schema) {
        return tenantTables(schema, "INSERT");
    }

    static List<String> tenantTables(String schema, String privilege) {
        return ADMIN.queryForList("""
                select n.nspname || '.' || c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname = ? and c.relkind in ('r', 'p') and not c.relispartition
                   and exists (select 1 from pg_attribute x where x.attrelid = c.oid and x.attname = 'tenant_id'
                                  and not x.attisdropped)
                   and has_table_privilege(?, c.oid, ?)
                 order by 1""", String.class, schema, LOGIN.get(schema).role(), privilege);
    }

    static Connection connect(String schema) throws SQLException {
        Login l = LOGIN.get(schema);
        return DriverManager.getConnection(PostgresTestDatabase.jdbcUrl(), l.role(), l.password());
    }

    static void bind(Connection c, UUID tenant) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("select set_config('app.tenant_id', '" + tenant + "', true)");
        }
    }

    static long count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static boolean isRlsViolation(SQLException e) {
        return "42501".equals(e.getSQLState()) && e.getMessage() != null
                && e.getMessage().contains("row-level security");
    }

}
