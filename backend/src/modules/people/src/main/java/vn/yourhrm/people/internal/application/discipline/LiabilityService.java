package vn.yourhrm.people.internal.application.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.MaterialLiabilityDecided;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.DecisionService.Decision;
import vn.yourhrm.people.internal.application.DecisionService.Issue;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport.Emp;
import vn.yourhrm.people.internal.domain.discipline.LiabilityRules;
import vn.yourhrm.people.internal.domain.discipline.LiabilityRules.Instalment;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Material liability (BR-PPL-083): HR records the damage and the compensation with a monthly plan (DRAFT), submits it
 * (MATERIAL_LIABILITY decision pending + Core workflow {@code hr.MATERIAL_LIABILITY}); on approval
 * {@code people.MaterialLiabilityDecided} asks Payroll for the deduction order. The monthly amount above
 * {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} of the current base salary is a warning (Payroll caps the real
 * deduction). Requires {@code hr.liability.view / update} (sensitive); hidden = 404.
 */
@Service
public class LiabilityService {

    static final Set<String> STATUSES = Set.of("DRAFT", "PENDING_APPROVAL", "APPROVED", "SETTLED", "CANCELLED");

    public record LiabilityView(UUID id, UUID employmentId, String employeeNo, String employeeName,
            UUID disciplineCaseId, UUID offboardingAssetId,
            LocalDate incidentDate, String description, BigDecimal damageAmount, BigDecimal compensationAmount,
            String currencyCode, BigDecimal monthlyAmount, LocalDate firstPayMonth, int instalmentCount,
            BigDecimal capPct, BigDecimal capAmount, boolean capWarning, UUID decisionId, String decisionNo,
            String status, String cancelReason, List<Instalment> plan, int version) {
    }

    public record NewLiability(UUID employmentId, UUID disciplineCaseId, UUID offboardingAssetId,
            LocalDate incidentDate, String description, BigDecimal damageAmount, BigDecimal compensationAmount,
            BigDecimal monthlyAmount, LocalDate firstPayMonth) {
    }

    public record SubmitRequest(String signatoryName, String signatoryTitle, Integer version) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final DisciplineSupport support;
    private final DecisionService decisions;
    private final BusinessClock clock;

    public LiabilityService(HrDb db, HrOutbox outbox, EmployeeAccess access, DisciplineSupport support,
            DecisionService decisions, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.support = support;
        this.decisions = decisions;
        this.clock = clock;
    }

    @HrTransactional
    public LiabilityView create(NewLiability n) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.LIABILITY_UPDATE, n.employmentId(), today);
        Emp e = support.employment(n.employmentId());
        if (n.incidentDate() == null || n.incidentDate().isAfter(today)) {
            throw new IllegalArgumentException("The incident date is required and cannot be in the future");
        }
        if (n.description() == null || n.description().isBlank()) {
            throw new IllegalArgumentException("Describe the damage");
        }
        if (n.damageAmount() == null || n.compensationAmount() == null || n.monthlyAmount() == null
                || n.firstPayMonth() == null) {
            throw new IllegalArgumentException("Damage, compensation, monthly amount and first pay month are required");
        }
        if (n.compensationAmount().compareTo(n.damageAmount()) > 0) {
            throw ApiException.unprocessable("compensation-above-damage",
                    "The compensation cannot exceed the damage (art. 129)");
        }
        List<Instalment> plan = LiabilityRules.plan(n.compensationAmount(), n.monthlyAmount(), n.firstPayMonth());
        BigDecimal capPct = capPct(e, n.firstPayMonth());
        BigDecimal capAmount = capAmount(e, capPct, n.firstPayMonth());
        boolean warning = capAmount != null && n.monthlyAmount().compareTo(capAmount) > 0;
        UUID id = db.jdbc().sql("""
                        insert into hr.liability_case (tenant_id, employment_id, legal_entity_id, discipline_case_id,
                               offboarding_asset_id, incident_date, description, damage_amount, compensation_amount,
                               monthly_amount, first_pay_month, instalment_count, cap_pct, cap_warning, status,
                               created_by, updated_by)
                        values (:t, :e, :le, :dc, :a, :d, :desc, :dmg, :comp, :m, :fm, :n, :cap, :w, 'DRAFT', :u, :u)
                        returning id""")
                .param("t", DisciplineSupport.tenant()).param("e", e.id()).param("le", e.legalEntityId())
                .param("dc", n.disciplineCaseId()).param("a", n.offboardingAssetId()).param("d", n.incidentDate())
                .param("desc", n.description().strip()).param("dmg", n.damageAmount())
                .param("comp", n.compensationAmount()).param("m", n.monthlyAmount())
                .param("fm", n.firstPayMonth().withDayOfMonth(1)).param("n", plan.size()).param("cap", capPct)
                .param("w", warning).param("u", DisciplineSupport.actor()).query(UUID.class).single();
        for (Instalment i : plan) {
            db.jdbc().sql("""
                            insert into hr.liability_instalment (tenant_id, liability_id, seq, pay_month, amount,
                                   created_by)
                            values (:t, :l, :s, :m, :a, :u)""")
                    .param("t", DisciplineSupport.tenant()).param("l", id).param("s", i.seq())
                    .param("m", i.payMonth()).param("a", i.amount()).param("u", DisciplineSupport.actor()).update();
        }
        if (n.offboardingAssetId() != null) {
            db.jdbc().sql("update hr.offboarding_asset set liability_id = :l where tenant_id = :t and id = :a")
                    .param("l", id).param("t", DisciplineSupport.tenant()).param("a", n.offboardingAssetId()).update();
        }
        return load(id);
    }

    @HrTransactional
    public LiabilityView submit(UUID id, SubmitRequest r) {
        Row row = actionable(id, r.version(), "DRAFT");
        Emp e = support.employment(row.employmentId());
        Decision d = decisions.issuePending(new Issue(e.legalEntityId(), "MATERIAL_LIABILITY", e.id(),
                row.firstPayMonth(), r.signatoryName(), r.signatoryTitle(), null));
        db.jdbc().sql("""
                        update hr.liability_case set status = 'PENDING_APPROVAL', decision_id = :d, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", d.id()).param("u", DisciplineSupport.actor()).param("t", DisciplineSupport.tenant())
                .param("id", id).update();
        LiabilityView v = load(id);
        Map<String, Object> summary = new LinkedHashMap<>();
        // No amount in the summary (pay data, P2); the amount only routes the approval.
        summary.put("instalmentCount", v.instalmentCount());
        summary.put("firstPayMonth", v.firstPayMonth().toString());
        summary.put("capWarning", v.capWarning());
        support.startApproval(DisciplineCatalogues.PROCESS_LIABILITY, DisciplineCatalogues.SUBJECT_LIABILITY, id,
                v.version(), e, summary, Map.of("compensationAmount", v.compensationAmount()), clock.today());
        return v;
    }

    @HrTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome, UUID workflowInstanceId) {
        Row row = row(id);
        if (!"PENDING_APPROVAL".equals(row.status())) {
            return Map.of("liabilityStatus", row.status());
        }
        if (!"APPROVED".equals(outcome)) {
            Decision d = decisions.find(row.decisionId()).orElseThrow();
            decisions.cancel(d.id(), d.version());
            db.jdbc().sql("""
                            update hr.liability_case set status = 'DRAFT', decision_id = null, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("t", DisciplineSupport.tenant()).param("id", id).update();
            return Map.of("liabilityStatus", "DRAFT");
        }
        Decision d = decisions.approve(row.decisionId(), workflowInstanceId);
        db.jdbc().sql("""
                        update hr.liability_case set status = 'APPROVED', workflow_instance_id = :wf,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("wf", workflowInstanceId).param("t", DisciplineSupport.tenant()).param("id", id).update();
        publish(id, d, "APPROVED");
        return Map.of("liabilityStatus", "APPROVED", "decisionNo", d.decisionNo());
    }

    /** Cancels a draft, or an approved plan (e.g. waived by the employer): Payroll closes its deduction order. */
    @HrTransactional
    public LiabilityView cancel(UUID id, String reason, Integer version) {
        Row row = actionable(id, version, "DRAFT", "APPROVED");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A cancellation needs a reason");
        }
        db.jdbc().sql("""
                        update hr.liability_case set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", reason.strip()).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", id).update();
        db.jdbc().sql("""
                        update hr.liability_instalment set status = 'CANCELLED', version = version + 1
                         where tenant_id = :t and liability_id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id).update();
        if ("APPROVED".equals(row.status())) {
            publish(id, decisions.find(row.decisionId()).orElseThrow(), "CANCELLED");
        }
        return load(id);
    }

    @HrTransactional(readOnly = true)
    public LiabilityView get(UUID id) {
        Row r = row(id);
        if (!access.can(PeoplePermissions.LIABILITY_VIEW, r.employmentId(), clock.today())) {
            throw ApiException.notFound("Material liability", id);
        }
        return load(id);
    }

    @HrTransactional(readOnly = true)
    public List<LiabilityView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.LIABILITY_VIEW, employmentId, clock.today());
        return db.jdbc().sql("""
                        select id from hr.liability_case where tenant_id = :t and employment_id = :e
                         order by incident_date desc""")
                .param("t", DisciplineSupport.tenant()).param("e", employmentId).query(UUID.class).list()
                .stream().map(this::load).toList();
    }

    /**
     * Tenant-wide list (P2C Dev8, gap 1): the liabilities of the employees in the caller's {@code hr.liability.view}
     * scope, filtered and paged, newest incident first.
     */
    @HrTransactional(readOnly = true)
    public DisciplineSupport.Page<LiabilityView> list(DisciplineSupport.ListFilter f) {
        DisciplineSupport.Page<UUID> ids = support.scopedPage("hr.liability_case", "incident_date",
                PeoplePermissions.LIABILITY_VIEW, STATUSES, f, access, clock.today());
        return new DisciplineSupport.Page<>(ids.items().stream().map(this::load).toList(), ids.total(), ids.page(),
                ids.size());
    }

    // ============================================================================================== internals

    private BigDecimal capPct(Emp e, LocalDate on) {
        return support.optionalParam(LiabilityRules.CAP_KEY, e.legalEntityId(), on)
                .map(v -> new BigDecimal(v.toString())).orElse(null);
    }

    private BigDecimal capAmount(Emp e, BigDecimal pct, LocalDate on) {
        if (pct == null) {
            return null;
        }
        Optional<BigDecimal> salary = db.jdbc().sql("""
                        select base_salary_amount from hr.salary_record
                         where tenant_id = :t and employment_id = :e and superseded_at is null
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by valid_from desc limit 1""")
                .param("t", DisciplineSupport.tenant()).param("e", e.id()).param("d", on)
                .query(BigDecimal.class).optional();
        return salary.map(s -> LiabilityRules.cap(s, pct)).orElse(null);
    }

    private void publish(UUID id, Decision d, String status) {
        LiabilityView v = load(id);
        Emp e = support.employment(v.employmentId());
        outbox.publish(new MaterialLiabilityDecided(DisciplineSupport.tenant(), e.legalEntityId(), e.personId(),
                e.id(), v.firstPayMonth(), id, d.id(), d.decisionNo(), v.compensationAmount(), v.currencyCode(),
                v.monthlyAmount(), v.firstPayMonth(), v.instalmentCount(), status));
    }

    private record Row(UUID id, UUID employmentId, LocalDate firstPayMonth, UUID decisionId, String status,
            int version) {
    }

    private Row row(UUID id) {
        return db.jdbc().sql("""
                        select id, employment_id, first_pay_month, decision_id, status, version
                          from hr.liability_case where tenant_id = :t and id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        DisciplineService.date(rs, 3), rs.getObject(4, UUID.class), rs.getString(5), rs.getInt(6)))
                .optional().orElseThrow(() -> ApiException.notFound("Material liability", id));
    }

    private Row actionable(UUID id, Integer version, String... statuses) {
        Row r = row(id);
        if (!access.can(PeoplePermissions.LIABILITY_UPDATE, r.employmentId(), clock.today())) {
            throw ApiException.notFound("Material liability", id);
        }
        DisciplineSupport.checkVersion(r.version(), version);
        if (!List.of(statuses).contains(r.status())) {
            throw ApiException.conflict("invalid-status-transition", "The liability is " + r.status());
        }
        return r;
    }

    private LiabilityView load(UUID id) {
        List<Instalment> plan = db.jdbc().sql("""
                        select seq, pay_month, amount from hr.liability_instalment
                         where tenant_id = :t and liability_id = :id order by seq""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new Instalment(rs.getInt(1), DisciplineService.date(rs, 2), rs.getBigDecimal(3)))
                .list();
        LiabilityView v = db.jdbc().sql("""
                        select l.id, l.employment_id, e.employee_no, p.full_name, l.discipline_case_id, l.offboarding_asset_id, l.incident_date,
                               l.description, l.damage_amount, l.compensation_amount, l.currency_code,
                               l.monthly_amount, l.first_pay_month, l.instalment_count, l.cap_pct, l.cap_warning,
                               l.decision_id, d.decision_no, l.status, l.cancel_reason, l.version
                          from hr.liability_case l
                          join hr.employment e on e.tenant_id = l.tenant_id and e.id = l.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join hr.decision d on d.tenant_id = l.tenant_id and d.id = l.decision_id
                         where l.tenant_id = :t and l.id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new LiabilityView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4),
                        rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), DisciplineService.date(rs, 7),
                        rs.getString(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getString(11),
                        rs.getBigDecimal(12), DisciplineService.date(rs, 13), rs.getInt(14), rs.getBigDecimal(15),
                        null, rs.getBoolean(16), rs.getObject(17, UUID.class), rs.getString(18), rs.getString(19),
                        rs.getString(20), plan, rs.getInt(21)))
                .single();
        BigDecimal capAmount = v.capPct() == null ? null
                : capAmount(support.employment(v.employmentId()), v.capPct(), v.firstPayMonth());
        return new LiabilityView(v.id(), v.employmentId(), v.employeeNo(), v.employeeName(), v.disciplineCaseId(),
                v.offboardingAssetId(),
                v.incidentDate(), v.description(), v.damageAmount(), v.compensationAmount(), v.currencyCode(),
                v.monthlyAmount(), v.firstPayMonth(), v.instalmentCount(), v.capPct(), capAmount, v.capWarning(),
                v.decisionId(), v.decisionNo(), v.status(), v.cancelReason(), v.plan(), v.version());
    }
}
