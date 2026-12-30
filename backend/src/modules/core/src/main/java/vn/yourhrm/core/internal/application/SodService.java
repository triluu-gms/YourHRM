package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.SegregationOfDuties;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Segregation of duties (BR-CORE-037, {@code core.sod_rule}): rule administration, the check when a role is granted
 * (PERMISSION_PAIR: the user's permissions during the new grant's period may not hold both sides of a rule), the
 * SAME_ACTOR check for modules and the workflow engine, and the conflict report over current assignments.
 */
@Service
public class SodService implements SegregationOfDuties {

    private static final Set<String> TYPES = Set.of("PERMISSION_PAIR", "SAME_ACTOR");
    private static final Set<String> ENFORCEMENTS = Set.of("BLOCK", "WARN");

    private final JdbcClient jdbc;
    private final BusinessClock clock;

    public SodService(JdbcClient jdbc, BusinessClock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record RuleView(UUID id, String code, String name, String ruleType, String permissionA,
            String permissionB, String processTypeCode, String enforcement, boolean system, String status,
            int version) {
    }

    public record RuleCommand(String code, String name, String ruleType, String permissionA, String permissionB,
            String processTypeCode, String enforcement, String status) {
    }

    /** One rule a user (or a planned grant) breaks. */
    public record Conflict(String ruleCode, String ruleName, String enforcement, String permissionA,
            String permissionB) {
    }

    /** Users whose current assignments break a rule (conflict report). */
    public record UserConflict(UUID userId, String login, String displayName, String ruleCode, String ruleName,
            String enforcement, String permissionA, String permissionB, List<String> rolesA, List<String> rolesB) {
    }

    /** Result of checking a planned grant. */
    public record GrantCheck(List<Conflict> blocking, List<Conflict> warnings) {

        public boolean blocked() {
            return !blocking.isEmpty();
        }
    }

    // ------------------------------------------------------------------------------------ administration

    @Transactional(readOnly = true)
    public List<RuleView> list() {
        return jdbc.sql(SELECT + " where tenant_id = :t order by code").param("t", tenant()).query(SodService::map).list();
    }

    @Transactional(readOnly = true)
    public RuleView get(UUID id) {
        return find(id);
    }

    @Transactional
    public RuleView create(RuleCommand c) {
        validate(c, true);
        UUID id = Ids.newId();
        try {
            jdbc.sql("""
                            insert into core.sod_rule (tenant_id, id, code, name, rule_type, permission_code_a,
                                   permission_code_b, process_type_code, enforcement, status, created_by, updated_by)
                            values (:t, :id, :code, :name, :type, :a, :b, :pt, :enf, :status, :u, :u)""")
                    .param("t", tenant()).param("id", id).param("code", c.code()).param("name", c.name())
                    .param("type", c.ruleType()).param("a", c.permissionA()).param("b", c.permissionB())
                    .param("pt", blankToNull(c.processTypeCode())).param("enf", c.enforcement())
                    .param("status", c.status() == null ? "ACTIVE" : c.status()).param("u", user()).update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "A SoD rule with code " + c.code() + " exists");
        }
        return find(id);
    }

    /** Updates name, permissions, enforcement and status. A system rule keeps its type and permissions. */
    @Transactional
    public RuleView update(UUID id, RuleCommand c, Integer expectedVersion) {
        RuleView current = find(id);
        if (expectedVersion != null && expectedVersion != current.version()) {
            throw ApiException.conflict("stale-version", "The rule was changed by someone else");
        }
        RuleCommand merged = new RuleCommand(current.code(), c.name() == null ? current.name() : c.name(),
                current.system() ? current.ruleType() : coalesce(c.ruleType(), current.ruleType()),
                current.system() ? current.permissionA() : coalesce(c.permissionA(), current.permissionA()),
                current.system() ? current.permissionB() : coalesce(c.permissionB(), current.permissionB()),
                current.system() ? current.processTypeCode() : c.processTypeCode(),
                coalesce(c.enforcement(), current.enforcement()), coalesce(c.status(), current.status()));
        validate(merged, false);
        jdbc.sql("""
                        update core.sod_rule set name = :name, rule_type = :type, permission_code_a = :a,
                               permission_code_b = :b, process_type_code = :pt, enforcement = :enf, status = :status,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("name", merged.name()).param("type", merged.ruleType()).param("a", merged.permissionA())
                .param("b", merged.permissionB()).param("pt", blankToNull(merged.processTypeCode()))
                .param("enf", merged.enforcement()).param("status", merged.status()).param("u", user())
                .param("t", tenant()).param("id", id).update();
        return find(id);
    }

    @Transactional
    public void delete(UUID id) {
        RuleView r = find(id);
        if (r.system()) {
            throw ApiException.conflict("system-rule", "A system SoD rule cannot be deleted; set it INACTIVE");
        }
        jdbc.sql("delete from core.sod_rule where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .update();
    }

    // ------------------------------------------------------------------------------------ system rules

    /** A SoD rule Core seeds in every tenant ({@code is_system}); the tenant may change its level or deactivate it. */
    record SystemRule(String code, String name, String ruleType, String permissionA, String permissionB,
            String processTypeCode, String enforcement) {
    }

    /**
     * PAY-P2C-12 (PAY-P2-23): the issuer of a PIT withholding certificate signs it = WARN by default; the tenant may
     * raise it to BLOCK or set it INACTIVE on the SoD screen. Codes of the Payroll catalogue (Core does not depend on
     * Payroll).
     */
    static final List<SystemRule> SYSTEM_RULES = List.of(new SystemRule("PAY_PIT_ISSUE_SIGN",
            "Người phát hành chứng từ khấu trừ TNCN tự ký / Issuer signs own PIT certificate", "SAME_ACTOR",
            "pay.pit.declaration", "pay.pit_sign.execute", "pay.PIT_CERTIFICATE", "WARN"));

    /**
     * Seeds the missing {@link #SYSTEM_RULES} in the bound tenant (PAY-P2C-12): idempotent, run at provisioning and by
     * Core's daily job with the system roles, so new and existing tenants get them. A rule is skipped when the tenant
     * already has one with its code (whatever the tenant changed: level, status), when the tenant made its own rule
     * on the same type and permission pair (no duplicate), or while a permission is not in the catalogue yet (the
     * module is not deployed; the next run seeds it). The process type is kept only when it is registered
     * ({@code core.process_type} FK); otherwise the rule applies to that permission pair on any object, which is what
     * the owner module's SAME_ACTOR check asks.
     *
     * @return the rules inserted
     */
    @Transactional
    public int seedSystemRules() {
        UUID t = tenant();
        int inserted = 0;
        for (SystemRule r : SYSTEM_RULES) {
            Boolean wanted = jdbc.sql("""
                            select not exists (select 1 from core.sod_rule where tenant_id = :t
                                                  and (code = :code or (rule_type = :type and permission_code_a = :a
                                                                         and permission_code_b = :b)))
                               and (select count(*) from core.permission
                                     where permission_code in (:a, :b) and is_active) = 2""")
                    .param("t", t).param("code", r.code()).param("type", r.ruleType()).param("a", r.permissionA())
                    .param("b", r.permissionB()).query(Boolean.class).single();
            if (!Boolean.TRUE.equals(wanted)) {
                continue;
            }
            inserted += jdbc.sql("""
                            insert into core.sod_rule (tenant_id, id, code, name, rule_type, permission_code_a,
                                   permission_code_b, process_type_code, enforcement, is_system, status)
                            values (:t, :id, :code, :name, :type, :a, :b,
                                    (select process_type_code from core.process_type where process_type_code = :pt),
                                    :enf, true, 'ACTIVE')
                            on conflict (tenant_id, code) do nothing""")
                    .param("t", t).param("id", Ids.newId()).param("code", r.code()).param("name", r.name())
                    .param("type", r.ruleType()).param("a", r.permissionA()).param("b", r.permissionB())
                    .param("pt", r.processTypeCode()).param("enf", r.enforcement()).update();
        }
        return inserted;
    }

    // ------------------------------------------------------------------------------------ checks

    /**
     * PERMISSION_PAIR rules a planned grant breaks: the user's permissions from every assignment overlapping
     * {@code [from, to)} plus the new role's permissions hold both sides of a rule, and at least one side comes from
     * the new role (an existing conflict is the report's business, not a reason to refuse an unrelated grant).
     */
    @Transactional(readOnly = true)
    public GrantCheck checkGrant(UUID userId, UUID roleId, LocalDate validFrom, LocalDate to) {
        UUID t = tenant();
        LocalDate from = validFrom == null ? clock.today() : validFrom;
        Set<String> added = new HashSet<>(jdbc.sql("""
                        select rp.permission_code from core.role_permission rp where rp.tenant_id = :t and rp.role_id = :r""")
                .param("t", t).param("r", roleId).query(String.class).list());
        Set<String> existing = new HashSet<>(jdbc.sql("""
                        select distinct rp.permission_code
                          from core.role_assignment ra
                          join core.role_permission rp on rp.tenant_id = ra.tenant_id and rp.role_id = ra.role_id
                         where ra.tenant_id = :t and ra.user_id = :u
                           and (ra.valid_to is null or ra.valid_to > :from)
                           and (cast(:to as date) is null or ra.valid_from < :to)""")
                .param("t", t).param("u", userId).param("from", from).param("to", to).query(String.class).list());
        Set<String> all = new HashSet<>(existing);
        all.addAll(added);
        List<Conflict> blocking = new ArrayList<>();
        List<Conflict> warnings = new ArrayList<>();
        for (RuleView r : activeRules("PERMISSION_PAIR", null)) {
            boolean both = all.contains(r.permissionA()) && all.contains(r.permissionB());
            boolean touched = added.contains(r.permissionA()) || added.contains(r.permissionB());
            if (both && touched) {
                Conflict c = new Conflict(r.code(), r.name(), r.enforcement(), r.permissionA(), r.permissionB());
                ("BLOCK".equals(r.enforcement()) ? blocking : warnings).add(c);
            }
        }
        return new GrantCheck(blocking, warnings);
    }

    /** Throws 422 {@code sod-conflict} when the planned grant breaks a BLOCK rule; returns the warnings otherwise. */
    public List<Conflict> enforceGrant(UUID userId, UUID roleId, LocalDate from, LocalDate to) {
        GrantCheck check = checkGrant(userId, roleId, from, to);
        if (check.blocked()) {
            throw ApiException.unprocessable("sod-conflict",
                    "The grant breaks segregation-of-duties rule(s) " + check.blocking().stream().map(Conflict::ruleCode)
                            .toList(), Map.of("conflicts", check.blocking()));
        }
        return check.warnings();
    }

    @Override
    @Transactional(readOnly = true)
    public SameActorCheck checkSameActor(String processTypeCode, String earlierPermission, UUID earlierActor,
            String laterPermission, UUID laterActor) {
        if (earlierActor == null || !earlierActor.equals(laterActor)) {
            return new SameActorCheck(false, List.of());
        }
        List<Rule> hits = activeRules("SAME_ACTOR", null).stream()
                .filter(r -> r.processTypeCode() == null || r.processTypeCode().equals(processTypeCode))
                .filter(r -> r.permissionA().equals(earlierPermission) && r.permissionB().equals(laterPermission))
                .map(SodService::toApi).toList();
        return new SameActorCheck(hits.stream().anyMatch(r -> "BLOCK".equals(r.enforcement())), hits);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Rule> sameActorRules(String processTypeCode) {
        // CORE-P2-16: the workflow engine uses these when a step opens. Each step exercises a permission (the process
        // type's approvalPermission, or the step's own); approvers who acted on an earlier step of the instance with
        // permissionA of an ACTIVE BLOCK rule are kept out of a step exercising permissionB (WorkflowEngine.openSlot).
        return activeRules("SAME_ACTOR", processTypeCode).stream().map(SodService::toApi).toList();
    }

    /**
     * Whether a BLOCK SAME_ACTOR rule of {@code rules} bars one person from exercising {@code earlier} and then
     * {@code later} on the same request (CORE-P2-16). WARN rules do not bar: they are for the owner modules' own
     * {@link #checkSameActor} warnings.
     */
    static boolean barred(List<Rule> rules, String earlier, String later) {
        return !blocking(rules, earlier, later).isEmpty();
    }

    /** The codes of the BLOCK SAME_ACTOR rules barring {@code earlier} then {@code later}. */
    static List<String> blocking(List<Rule> rules, String earlier, String later) {
        if (earlier == null || later == null) {
            return List.of();
        }
        return rules.stream().filter(r -> "SAME_ACTOR".equals(r.ruleType()) && "BLOCK".equals(r.enforcement()))
                .filter(r -> r.permissionA().equals(earlier) && r.permissionB().equals(later))
                .map(Rule::code).toList();
    }

    /** Conflict report: users whose assignments valid today break an ACTIVE PERMISSION_PAIR rule. */
    @Transactional(readOnly = true)
    public List<UserConflict> conflicts() {
        UUID t = tenant();
        LocalDate today = clock.today();
        record Holding(UUID userId, String login, String displayName, String permission, String roleCode) {
        }
        List<Holding> rows = jdbc.sql("""
                        select u.id, u.login, u.display_name, rp.permission_code, r.code
                          from core.role_assignment ra
                          join core.user_account u on u.tenant_id = ra.tenant_id and u.id = ra.user_id
                          join core.role r on r.tenant_id = ra.tenant_id and r.id = ra.role_id
                          join core.role_permission rp on rp.tenant_id = ra.tenant_id and rp.role_id = ra.role_id
                         where ra.tenant_id = :t and ra.valid_from <= :d and (ra.valid_to is null or ra.valid_to > :d)
                           and u.status in ('ACTIVE', 'INVITED', 'LOCKED')""")
                .param("t", t).param("d", today)
                .query((rs, n) -> new Holding(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)))
                .list();
        Map<UUID, Map<String, Set<String>>> byUser = new LinkedHashMap<>();
        Map<UUID, Holding> who = new LinkedHashMap<>();
        for (Holding h : rows) {
            byUser.computeIfAbsent(h.userId(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(h.permission(), k -> new java.util.TreeSet<>()).add(h.roleCode());
            who.putIfAbsent(h.userId(), h);
        }
        List<UserConflict> out = new ArrayList<>();
        List<RuleView> rules = activeRules("PERMISSION_PAIR", null);
        byUser.forEach((userId, perms) -> {
            for (RuleView r : rules) {
                if (perms.containsKey(r.permissionA()) && perms.containsKey(r.permissionB())) {
                    Holding h = who.get(userId);
                    out.add(new UserConflict(userId, h.login(), h.displayName(), r.code(), r.name(), r.enforcement(),
                            r.permissionA(), r.permissionB(), List.copyOf(perms.get(r.permissionA())),
                            List.copyOf(perms.get(r.permissionB()))));
                }
            }
        });
        return out;
    }

    // ------------------------------------------------------------------------------------ helpers

    private List<RuleView> activeRules(String type, String processTypeCode) {
        return jdbc.sql(SELECT + """
                         where tenant_id = :t and status = 'ACTIVE' and rule_type = :type
                           and (cast(:pt as text) is null or process_type_code is null or process_type_code = :pt)
                         order by code""")
                .param("t", tenant()).param("type", type).param("pt", processTypeCode).query(SodService::map).list();
    }

    private void validate(RuleCommand c, boolean creating) {
        if (creating && (c.code() == null || !c.code().matches("^[A-Z][A-Z0-9_]{1,59}$"))) {
            throw ApiException.unprocessable("invalid-code", "Rule code must be upper case letters, digits and _");
        }
        if (c.name() == null || c.name().isBlank()) {
            throw ApiException.unprocessable("name-required", "A rule name is required");
        }
        if (!TYPES.contains(c.ruleType())) {
            throw ApiException.unprocessable("invalid-rule-type", "ruleType must be PERMISSION_PAIR or SAME_ACTOR");
        }
        if (c.enforcement() != null && !ENFORCEMENTS.contains(c.enforcement())) {
            throw ApiException.unprocessable("invalid-enforcement", "enforcement must be BLOCK or WARN");
        }
        if (c.status() != null && !Set.of("ACTIVE", "INACTIVE").contains(c.status())) {
            throw ApiException.unprocessable("invalid-status", "status must be ACTIVE or INACTIVE");
        }
        if ("PERMISSION_PAIR".equals(c.ruleType()) && c.permissionA() != null
                && c.permissionA().equals(c.permissionB())) {
            throw ApiException.unprocessable("same-permission", "A permission pair needs two different permissions");
        }
        for (String p : new String[] {c.permissionA(), c.permissionB()}) {
            if (p == null || !jdbc.sql("select exists (select 1 from core.permission where permission_code = :p and is_active)")
                    .param("p", p).query(Boolean.class).single()) {
                throw ApiException.unprocessable("unknown-permission", "Unknown permission " + p);
            }
        }
        String pt = blankToNull(c.processTypeCode());
        if (pt != null) {
            if (!"SAME_ACTOR".equals(c.ruleType())) {
                throw ApiException.unprocessable("process-type-not-allowed",
                        "Only SAME_ACTOR rules are limited to a process type");
            }
            if (!jdbc.sql("select exists (select 1 from core.process_type where process_type_code = :p)")
                    .param("p", pt).query(Boolean.class).single()) {
                throw ApiException.unprocessable("unknown-process-type", "Unknown process type " + pt);
            }
        }
    }

    private RuleView find(UUID id) {
        return jdbc.sql(SELECT + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(SodService::map).optional().orElseThrow(() -> ApiException.notFound("SoD rule", id));
    }

    private static final String SELECT = """
            select id, code, name, rule_type, permission_code_a, permission_code_b, process_type_code, enforcement,
                   is_system, status, version
              from core.sod_rule
            """;

    private static RuleView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RuleView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9),
                rs.getString(10), rs.getInt(11));
    }

    private static Rule toApi(RuleView r) {
        return new Rule(r.code(), r.name(), r.ruleType(), r.permissionA(), r.permissionB(), r.processTypeCode(),
                r.enforcement());
    }

    private static String coalesce(String a, String b) {
        return a == null ? b : a;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
