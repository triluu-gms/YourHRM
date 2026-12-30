package vn.yourhrm.core.internal.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CoreEvents.RoleChanged;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.SystemRoles;
import vn.yourhrm.core.internal.domain.FieldMaskLevel;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * System role templates (US-CORE-033). A template selects permissions from the global catalogue by rule, so a
 * module that registers new permissions is covered by the next {@link #syncSystemRoles()} without a template
 * change. System roles are read-only for tenants (US-CORE-034), so syncing may overwrite their matrix.
 * {@link #TEMPLATE_VERSION} is stamped on the role ({@code core.role.template_version}); bump it when a rule changes.
 */
@Service
public class SystemRoleService implements SystemRoles {

    // 3: LINE_MANAGER gains att.leave_request.view_attachment (ATT-061)
    // 4: Dev4 ta-p2-r4 (D-ta-r3-dev4-03): HR_ADMIN names att.timesheet_dispute.close (closing comment-only disputes)
    //    (on pay/p2, 4 was: no role gets INTEGRATION_ONLY, PAY-P2-06)
    // 5: merge of ta/p2 and pay/p2 into main: both version-4 changes, so tenants on either 4 sync again
    // 6: P2C round (Dev1): the P2 self-service and manager permissions of T&A, People, Recruitment, SaaS and Core go
    //    into ESS, LINE_MANAGER and FORMER_EMPLOYEE (decision CORE-P2C-01)
    // 7: P2C round 2 (R2-Dev1): LINE_MANAGER gains att.timesheet.view on the managed units (CORE-P2C-01 final)
    public static final int TEMPLATE_VERSION = 7;

    private static final Logger log = LoggerFactory.getLogger(SystemRoleService.class);

    /** A catalogue entry as seen by the template rules. */
    record Permission(String code, String module, String action) {
    }

    /** Naming convention of a module's self-service permission (scope SELF through the ESS role). */
    static final String SELF_SUFFIX = ".self";

    /**
     * Module permissions Core's document service re-checks when a user downloads a document of their own (owner
     * resolution with SELF scope): Payroll's payslip PDF (decision P15-02), People's signed labour contracts,
     * appendices and decisions (US-PPL-073/077: "my documents"). Held through ESS with scope SELF only.
     */
    static final Set<String> SELF_DOCUMENT_VIEW = Set.of("pay.payslip.view", "hr.contract.view", "hr.decision.view");

    /**
     * People's employee self-service (EP-PPL-10; AC audit 2026-12-10: without them a real ESS user got 403 on every
     * {@code /people/me} page): my profile, family, bank accounts and resignation, and the requests on them.
     */
    static final Set<String> PEOPLE_ESS = Set.of("hr.ess.view", "hr.ess.request");

    /**
     * Time &amp; Attendance self-service leave (ATT-061, review 2026-12-07 Q5): my attendance pages, requesting leave and
     * seeing my requests (also the evidence files, which Core re-checks with {@code att.leave_request.view}).
     */
    static final Set<String> ATTENDANCE_LEAVE_ESS = Set.of("att.ess.view", "att.leave_request.create",
            "att.leave_request.view");

    /**
     * Time &amp; Attendance self-service (BR-ATT-080; BRD review 2026-12-07 Q5, R2-06): my attendance pages, a correction
     * request of my own day with attachments (BR-ATT-036), self-registered overtime and my consent to overtime a
     * manager planned (BR-ATT-040). Scope SELF, so the T&amp;A services only ever reach the caller's own employments.
     */
    static final Set<String> ATTENDANCE_ESS = Set.of("att.ess.view", "att.timesheet_correction.request",
            "att.overtime.request", "att.overtime.consent");

    /**
     * Time &amp; Attendance for the line manager (ATT-061, BRD review 2026-12-07 §3.3): the supporting files of the leave
     * requests of the employees of the units they manage (derived scope ORG_UNIT with subtree), which they approve.
     * T&amp;A audits every download.
     */
    static final Set<String> ATTENDANCE_LINE_MANAGER = Set.of("att.leave_request.view_attachment");

    // P2C Dev1 (CORE-P2C-01, D-ta-dev1-10, D-ta-int-05, TA-P2-05) ---------------------------------------------------
    /**
     * Time &amp; Attendance P2 self-service, scope SELF: the paid menstrual break declaration (BR-ATT-035), mobile / web
     * check-in (BR-ATT-023/024), shift swap requests (BR-ATT-019), trip / WFH requests (BR-ATT-070) and the monthly
     * timesheet confirmation (BR-ATT-077), and the own TOIL balance (Dev3 input). Never the health data views.
     */
    static final Set<String> ATTENDANCE_ESS_P2 = Set.of("att.menstrual_break.declare", "att.punch.checkin",
            "att.shift_swap.request", "att.trip.request", "att.timesheet.confirm", "att.toil.view");

    /**
     * Time &amp; Attendance P2 for the line manager, derived scope = the managed units with their subtree: the MSS
     * dashboard (BR-ATT-081), the team calendar (BR-ATT-069), reading the team's timesheets and the unit sign-off
     * before the close (BR-ATT-078: one cannot sign what one cannot see, CORE-P2C-01), the team's leave balances,
     * planning overtime (BR-ATT-040) and rosters. Not the health data (menstrual break, SI claim data) nor the raw
     * punches. Reading the team's leave, overtime, trip and shift-swap records stays not granted (ATT-061, kept by
     * CORE-P2C-01: the manager approves from the workflow task and opens evidence with view_attachment).
     */
    static final Set<String> ATTENDANCE_LINE_MANAGER_P2 = Set.of("att.mss.view", "att.team_calendar.view",
            "att.timesheet.view", "att.timesheet.signoff", "att.leave_balance.view", "att.overtime.request",
            "att.roster.view");

    /**
     * People MSS for the line manager (BR-PPL-121/122, BR-PPL-060/062, BR-PPL-090..094): my team, initiating a
     * transfer / promotion (through approval), delegating my approvals, the checklist tasks assigned to the manager
     * of the employee and the manager review of appraisals. Not the employee profile list ({@code hr.employee.view}).
     */
    static final Set<String> PEOPLE_LINE_MANAGER = Set.of("hr.mss.team.view", "hr.mss.change.initiate",
            "hr.mss.delegation.manage", "hr.checklist.view", "hr.checklist_task.update", "hr.appraisal.review");

    /**
     * Recruitment for every employee (BR-REC-032/036/055): a panelist fills in their own scorecard and sees the
     * applications they are assigned to (membership is checked on every call, the scope does not widen it); an
     * employee refers a candidate with scope SELF. The internal job board is {@code rec.internal_board.self}.
     */
    static final Set<String> RECRUITMENT_ESS = Set.of("rec.scorecard.submit", "rec.application.view_assigned",
            "rec.referral.submit");

    /**
     * Recruitment for the hiring manager (BRD 05 §2 "Line manager / Hiring manager", BR-REC-007/011/032/033): raise
     * requisitions for the units in scope and follow them, see the openings and the interviews of those units, and the
     * applications they are assigned to. Not the proposed salary range ({@code rec.requisition.compensation_view}).
     */
    static final Set<String> RECRUITMENT_LINE_MANAGER = Set.of("rec.requisition.create", "rec.requisition.view",
            "rec.opening.view", "rec.interview.view", "rec.scorecard.submit", "rec.application.view_assigned");

    /** SaaS privacy self-service (US-SAAS-041): my notices, consents and data subject requests, scope SELF. */
    static final Set<String> SAAS_PRIVACY_SELF = Set.of("saas.privacy_self.update");

    /** Core for the line manager: the org chart and the positions of the managed units (BR-CORE-016/022). */
    static final Set<String> CORE_LINE_MANAGER_P2 = Set.of("core.org_chart.view", "core.position.view");

    static boolean essP2(String code) {
        return ATTENDANCE_ESS_P2.contains(code) || RECRUITMENT_ESS.contains(code) || SAAS_PRIVACY_SELF.contains(code);
    }

    static boolean lineManagerP2(String code) {
        return ATTENDANCE_LINE_MANAGER_P2.contains(code) || PEOPLE_LINE_MANAGER.contains(code)
                || RECRUITMENT_LINE_MANAGER.contains(code) || CORE_LINE_MANAGER_P2.contains(code);
    }
    // end P2C Dev1

    // Dev4 ta-p2-r4 (D-ta-r3-dev4-03) ------------------------------------------------------------------------------
    /**
     * Time &amp; Attendance permissions HR_ADMIN must hold whatever the general rule below excludes (it already takes
     * every {@code att.timesheet.*} permission): closing a comment-only timesheet dispute with a reason
     * ({@code att.timesheet_dispute.close}, D-ta-r2-dev4-02), which unblocks the managers' sign-off.
     */
    static final Set<String> ATTENDANCE_HR_ADMIN = Set.of("att.timesheet_dispute.close");
    // end Dev4 ta-p2-r4

    /**
     * Permissions of system integrations only (decision PAY-P2-06): never in a system role, not even the owner's; the
     * Tenant Admin grants them to the integration account's role on purpose. Payroll's variable-input API.
     */
    static final Set<String> INTEGRATION_ONLY = Set.of("pay.input.api");

    /** Self-service a former employee keeps: own payslips and PIT certificates / annual income summary. */
    static final Set<String> FORMER_EMPLOYEE_SELF = Set.of("pay.payslip.self", "pay.pit.self");

    private record Template(String code, String nameVi, String nameEn, FieldMaskLevel mask,
            Predicate<Permission> includes) {
    }

    private static final List<Template> TEMPLATES = List.of(
            new Template(SystemRoleCodes.TENANT_OWNER, "Chủ sở hữu tenant", "Tenant Owner", FieldMaskLevel.NONE,
                    p -> true),
            // HR administration of master data and users; role design and the company profile stay with the owner.
            new Template(SystemRoleCodes.HR_ADMIN, "Quản trị nhân sự", "HR Admin", FieldMaskLevel.NONE,
                    p -> !p.code().startsWith("core.role.") && !p.code().equals(CorePermissions.COMPANY_GROUP_UPDATE)
                            && !p.code().equals(CorePermissions.LEGAL_ENTITY_CREATE)
                            && !p.code().startsWith("core.support_session.")
                            || ATTENDANCE_HR_ADMIN.contains(p.code())), // Dev4 ta-p2-r4
            // Employee self-service, scope SELF: the employer's profile and structure, plus every module's
            // self-service permission (code ending in ".self", e.g. pay.payslip.self, pay.pit.self, pay.loan.self)
            // and the module permissions Core re-checks on the user's own documents (SELF_DOCUMENT_VIEW).
            new Template(SystemRoleCodes.ESS, "Nhân viên tự phục vụ", "Employee self-service", FieldMaskLevel.NONE,
                    p -> p.code().equals(CorePermissions.COMPANY_GROUP_VIEW)
                            || p.code().equals(CorePermissions.ORG_UNIT_VIEW) || p.code().endsWith(SELF_SUFFIX)
                            || SELF_DOCUMENT_VIEW.contains(p.code()) || PEOPLE_ESS.contains(p.code())
                            || ATTENDANCE_LEAVE_ESS.contains(p.code())
                            || ATTENDANCE_ESS.contains(p.code()) || essP2(p.code())),
            new Template(SystemRoleCodes.LINE_MANAGER, "Quản lý trực tiếp", "Line manager", FieldMaskLevel.PII,
                    p -> p.code().equals(CorePermissions.ORG_UNIT_VIEW) || p.code().equals(CorePermissions.LOCATION_VIEW)
                            || p.code().equals(CorePermissions.JOB_CATALOGUE_VIEW)
                            || ATTENDANCE_LINE_MANAGER.contains(p.code()) || lineManagerP2(p.code())),
            // Former employees keep read access to their own payslips and PIT certificates (GAP-036, BR-SAAS-017) and
            // their signed contracts and decisions within the access window (US-PPL-077); other self-service (loans,
            // requests, the People ESS pages) ends with the employment.
            new Template(SystemRoleCodes.FORMER_EMPLOYEE, "Nhân viên đã nghỉ việc", "Former employee",
                    FieldMaskLevel.NONE, p -> p.code().equals(CorePermissions.COMPANY_GROUP_VIEW)
                            || FORMER_EMPLOYEE_SELF.contains(p.code()) || SELF_DOCUMENT_VIEW.contains(p.code())
                            || SAAS_PRIVACY_SELF.contains(p.code())),
            // Read-only everywhere, sensitive and pay data masked.
            new Template(SystemRoleCodes.AUDITOR, "Kiểm toán viên", "Auditor", FieldMaskLevel.PII_AND_PAY,
                    p -> "VIEW".equals(p.action())));

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final SodService sod;

    public SystemRoleService(JdbcClient jdbc, ApplicationEventPublisher events, SodService sod) {
        this.jdbc = jdbc;
        this.events = events;
        this.sod = sod;
    }

    @Override
    @Transactional
    public int syncSystemRoles() {
        UUID tenant = TenantContext.current().tenantId();
        List<Permission> catalogue = jdbc.sql("""
                        select permission_code, owner_module, action from core.permission where is_active
                         order by permission_code""")
                .query((rs, n) -> new Permission(rs.getString(1), rs.getString(2), rs.getString(3))).list();
        int changed = 0;
        for (Template t : TEMPLATES) {
            Map<String, FieldMaskLevel> wanted = new LinkedHashMap<>();
            catalogue.stream().filter(t.includes()).filter(p -> !INTEGRATION_ONLY.contains(p.code()))
                    .forEach(p -> wanted.put(p.code(), t.mask()));
            if (sync(tenant, t, wanted)) {
                changed++;
            }
        }
        sod.seedSystemRules(); // PAY-P2C-12: the system SoD rules come with the system roles (not counted)
        return changed;
    }

    // Dev4 ta-p2-r4 (D-ta-r3-dev4-03) ------------------------------------------------------------------------------
    /**
     * Re-syncs the system roles of the current tenant when one of them was built by an older {@link #TEMPLATE_VERSION}
     * (a tenant provisioned before a template change, e.g. HR_ADMIN without {@code att.timesheet_dispute.close});
     * returns the roles changed, 0 when the tenant is current or has no system roles yet (provisioning seeds them).
     * A system role without a template version was not built from a template (hand-made data) and does not count.
     * Run by Core's daily job ({@code SYSTEM_ROLES} step), so a deploy reaches every provisioned tenant.
     */
    @Transactional
    public int syncIfTemplateOutdated() {
        UUID tenant = TenantContext.current().tenantId();
        Boolean outdated = jdbc.sql("""
                        select exists (select 1 from core.role where tenant_id = :t and is_system
                                          and template_version < :v)""")
                .param("t", tenant).param("v", TEMPLATE_VERSION).query(Boolean.class).single();
        if (Boolean.TRUE.equals(outdated)) {
            return syncSystemRoles();
        }
        sod.seedSystemRules(); // PAY-P2C-12: idempotent, catches a module whose permissions were registered later
        return 0;
    }
    // end Dev4 ta-p2-r4

    /** Creates or updates one system role; returns true when anything changed. */
    private boolean sync(UUID tenant, Template t, Map<String, FieldMaskLevel> wanted) {
        record Existing(UUID id, boolean system) {
        }
        Optional<Existing> existing = jdbc.sql("select id, is_system from core.role where tenant_id = :t and code = :c")
                .param("t", tenant).param("c", t.code())
                .query((rs, n) -> new Existing(rs.getObject(1, UUID.class), rs.getBoolean(2))).optional();
        if (existing.isPresent() && !existing.get().system()) {
            log.warn("Tenant {} has a custom role {}; system role not seeded", tenant, t.code());
            return false;
        }
        UUID roleId;
        boolean changed = false;
        if (existing.isEmpty()) {
            roleId = Ids.newId();
            jdbc.sql("""
                            insert into core.role (tenant_id, id, code, name_vi, name_en, is_system, template_version)
                            values (:t, :id, :c, :vi, :en, true, :v)""")
                    .param("t", tenant).param("id", roleId).param("c", t.code()).param("vi", t.nameVi())
                    .param("en", t.nameEn()).param("v", TEMPLATE_VERSION).update();
            changed = true;
        } else {
            roleId = existing.get().id();
            changed = jdbc.sql("""
                            update core.role set template_version = :v, name_vi = :vi, name_en = :en
                             where tenant_id = :t and id = :id
                               and (template_version is distinct from :v or name_vi <> :vi or name_en <> :en)""")
                    .param("v", TEMPLATE_VERSION).param("vi", t.nameVi()).param("en", t.nameEn())
                    .param("t", tenant).param("id", roleId).update() > 0;
        }
        Map<String, String> current = new LinkedHashMap<>();
        jdbc.sql("select permission_code, field_mask_level from core.role_permission where tenant_id = :t and role_id = :r")
                .param("t", tenant).param("r", roleId)
                .query(rs -> {
                    current.put(rs.getString(1), rs.getString(2));
                });
        for (String code : current.keySet()) {
            if (!wanted.containsKey(code)) {
                jdbc.sql("delete from core.role_permission where tenant_id = :t and role_id = :r and permission_code = :p")
                        .param("t", tenant).param("r", roleId).param("p", code).update();
                changed = true;
            }
        }
        for (Map.Entry<String, FieldMaskLevel> w : wanted.entrySet()) {
            String mask = w.getValue().name();
            if (!current.containsKey(w.getKey())) {
                jdbc.sql("""
                                insert into core.role_permission (tenant_id, role_id, permission_code, field_mask_level)
                                values (:t, :r, :p, :m)""")
                        .param("t", tenant).param("r", roleId).param("p", w.getKey()).param("m", mask).update();
                changed = true;
            } else if (!mask.equals(current.get(w.getKey()))) {
                jdbc.sql("""
                                update core.role_permission set field_mask_level = :m
                                 where tenant_id = :t and role_id = :r and permission_code = :p""")
                        .param("m", mask).param("t", tenant).param("r", roleId).param("p", w.getKey()).update();
                changed = true;
            }
        }
        if (changed) {
            events.publishEvent(new RoleChanged(tenant, roleId, existing.isEmpty() ? "SYSTEM_SEEDED" : "SYSTEM_UPGRADED"));
        }
        return changed;
    }
}
