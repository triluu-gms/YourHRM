package vn.yourhrm.recruitment.internal.referral;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.api.ReferralBonusInstructed;
import vn.yourhrm.recruitment.internal.hire.HireOutbox;
import vn.yourhrm.recruitment.internal.hire.HiringOutcome;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.privacy.CandidateCipher;
import vn.yourhrm.recruitment.internal.privacy.CandidateCipher.Sealed;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Employee referrals (P-REC-11, BR-REC-055..057, REC-P9):
 * <ul>
 *   <li>programmes: bonus, qualifying condition (HIRED / PASSED_PROBATION / DAYS_AFTER_START), validity
 *       {@code [valid_from, valid_to)}, eligibility {@code {orgUnitIds, jobOpeningIds}}, exclusions
 *       {@code {employmentIds}};</li>
 *   <li>ESS submission under the referrer's SELF scope: the referred person becomes a candidate with a PENDING
 *       {@code REFERRAL_CONTACT} consent reference; nothing is processed until the SaaS registry answers
 *       {@code hasConsent()} (BR-REC-059), then HR opens the application (source REFERRAL);</li>
 *   <li>the referrer sees a coarse stage only, never the evaluation (BR-REC-056);</li>
 *   <li>qualification on People's outcomes ({@link HiringOutcome}), the bonus instruction to Payroll
 *       ({@code rec.ReferralBonusInstructed}) and a REFERRAL_BONUS cost row; {@code pay.ReferralBonusPaid} closes it.</li>
 * </ul>
 */
@Service
public class ReferralService {

    static final String PURPOSE = "REFERRAL_CONTACT";

    public record ProgramView(UUID id, String code, String name, BigDecimal bonusAmount, String currencyCode,
            String componentCode, String qualifyingCondition, Integer qualifyingDays, String eligibility,
            String exclusions, LocalDate validFrom, LocalDate validTo, String status) {
    }

    public record ProgramCommand(String name, BigDecimal bonusAmount, String componentCode,
            String qualifyingCondition, Integer qualifyingDays, Map<String, List<UUID>> eligibility,
            Map<String, List<UUID>> exclusions, LocalDate validFrom, LocalDate validTo, String status) {
    }

    public record SubmitCommand(UUID jobOpeningId, UUID referrerEmploymentId, String familyName, String givenName,
            String fullName, String email, String phone, String relationshipCode) {
    }

    /** The referrer's view: no evaluation, no rejection reason (BR-REC-056). */
    public record MyReferral(UUID id, String candidateName, String openingTitle, Instant submittedAt, String stage,
            BigDecimal bonusAmount) {
    }

    public record ReferralView(UUID id, UUID programId, String programCode, UUID referrerEmploymentId,
            UUID candidateId, String candidateName, UUID jobOpeningId, String openingTitle, UUID applicationId,
            String applicationStatus, String status, Instant submittedAt, Instant qualifiedAt, BigDecimal bonusAmount,
            UUID payrollInstructionId, Instant bonusPaidAt, String notQualifiedReason, String relationshipCode) {
    }

    private final RecDb db;
    private final CandidateCipher cipher;
    private final HireOutbox outbox;
    private final AuthorizationService authz;
    private final ObjectProvider<ConsentChecks> consents;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final JsonMapper json;

    public ReferralService(RecDb db, CandidateCipher cipher, HireOutbox outbox, AuthorizationService authz,
            ObjectProvider<ConsentChecks> consents, AuditLog audit, BusinessClock clock, JsonMapper json) {
        this.db = db;
        this.cipher = cipher;
        this.outbox = outbox;
        this.authz = authz;
        this.consents = consents;
        this.audit = audit;
        this.clock = clock;
        this.json = json;
    }

    // ================================================================================================ programmes

    @RecTransactional(readOnly = true)
    public List<ProgramView> programs(boolean activeOnly) {
        return db.jdbc().sql(PROGRAM_SQL + " where tenant_id = :t"
                        + (activeOnly ? " and status = 'ACTIVE' and valid_from <= :d and (valid_to is null or valid_to > :d)"
                        : "") + " order by valid_from desc, code")
                .param("t", tenant()).param("d", clock.today()).query(ReferralService::program).list();
    }

    @RecTransactional
    public ProgramView saveProgram(String code, ProgramCommand c) {
        if (code == null || !code.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            throw ApiException.unprocessable("invalid-program-code", "Code: upper case letters, digits, _");
        }
        if (c.name() == null || c.name().isBlank() || c.bonusAmount() == null || c.bonusAmount().signum() < 0
                || c.validFrom() == null) {
            throw ApiException.unprocessable("invalid-program", "Name, a bonus >= 0 and valid_from are required");
        }
        String cond = c.qualifyingCondition() == null ? "PASSED_PROBATION" : c.qualifyingCondition();
        if (!Set.of("HIRED", "PASSED_PROBATION", "DAYS_AFTER_START").contains(cond)) {
            throw ApiException.unprocessable("invalid-qualifying-condition", "HIRED, PASSED_PROBATION or "
                    + "DAYS_AFTER_START");
        }
        if ("DAYS_AFTER_START".equals(cond) && (c.qualifyingDays() == null || c.qualifyingDays() <= 0)) {
            throw ApiException.unprocessable("qualifying-days-required", "DAYS_AFTER_START needs qualifying days");
        }
        if (c.validTo() != null && !c.validTo().isAfter(c.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "valid_to (exclusive) must be after valid_from");
        }
        String status = c.status() == null ? "ACTIVE" : c.status();
        db.jdbc().sql("""
                        insert into rec.referral_program (tenant_id, code, name, bonus_amount, component_code,
                               qualifying_condition, qualifying_days, eligibility, exclusions, valid_from, valid_to,
                               status, created_by, updated_by)
                        values (:t, :code, :name, :bonus, :comp, :cond, :days, cast(:elig as jsonb),
                                cast(:excl as jsonb), :from, :to, :status, :u, :u)
                        on conflict (tenant_id, code) do update set name = excluded.name,
                               bonus_amount = excluded.bonus_amount, component_code = excluded.component_code,
                               qualifying_condition = excluded.qualifying_condition,
                               qualifying_days = excluded.qualifying_days, eligibility = excluded.eligibility,
                               exclusions = excluded.exclusions, valid_from = excluded.valid_from,
                               valid_to = excluded.valid_to, status = excluded.status, updated_by = :u,
                               version = rec.referral_program.version + 1
                        """).param("t", tenant()).param("code", code).param("name", c.name().strip())
                .param("bonus", c.bonusAmount()).param("comp", c.componentCode()).param("cond", cond)
                .param("days", "DAYS_AFTER_START".equals(cond) ? c.qualifyingDays() : null)
                .param("elig", json.writeValueAsString(c.eligibility() == null ? Map.of() : c.eligibility()))
                .param("excl", json.writeValueAsString(c.exclusions() == null ? Map.of() : c.exclusions()))
                .param("from", c.validFrom()).param("to", c.validTo()).param("status", status)
                .param("u", user()).update();
        return db.jdbc().sql(PROGRAM_SQL + " where tenant_id = :t and code = :c").param("t", tenant())
                .param("c", code).query(ReferralService::program).single();
    }

    // ================================================================================================ ESS

    /** ESS: an employee refers someone for an opening (SELF scope of {@code rec.referral.submit}). */
    @RecTransactional
    public MyReferral submit(SubmitCommand c) {
        UUID referrer = referrer(c.referrerEmploymentId());
        if (c.jobOpeningId() == null || blank(c.fullName()) || (blank(c.email()) && blank(c.phone()))) {
            throw ApiException.unprocessable("invalid-referral", "Opening, name and an e-mail or phone are required");
        }
        Opening o = opening(c.jobOpeningId()).filter(op -> "OPEN".equals(op.status()))
                .orElseThrow(() -> ApiException.unprocessable("opening-not-open", "The opening is not open"));
        UUID candidate = findOrCreateCandidate(c);
        UUID candidateEmployment = db.jdbc().sql("""
                        select employee_employment_id from rec.candidate where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", candidate).query(UUID.class).optional().orElse(null);
        if (referrer.equals(candidateEmployment)) {
            throw ApiException.unprocessable("self-referral", "An employee cannot refer themselves");
        }
        UUID program = programFor(o, referrer).orElse(null);
        UUID id;
        try {
            id = db.jdbc().sql("""
                            insert into rec.referral (tenant_id, referral_program_id, referrer_employment_id,
                                   referrer_user_account_id, candidate_id, job_opening_id, relationship_code, status,
                                   created_by, updated_by)
                            values (:t, :p, :r, :u, :c, :o, :rel, 'CONSENT_PENDING', :u, :u) returning id""")
                    .param("t", tenant()).param("p", program).param("r", referrer).param("u", user())
                    .param("c", candidate).param("o", o.id()).param("rel", c.relationshipCode())
                    .query(UUID.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("already-referred", "This person was already referred for the opening");
        }
        boolean hasRef = db.jdbc().sql("""
                        select count(*) > 0 from rec.candidate_consent_ref
                         where tenant_id = :t and candidate_id = :c and purpose_code = :p""")
                .param("t", tenant()).param("c", candidate).param("p", PURPOSE).query(Boolean.class).single();
        if (!hasRef) {
            db.jdbc().sql("""
                            insert into rec.candidate_consent_ref (tenant_id, candidate_id, purpose_code, cached_status,
                                   created_by, updated_by)
                            values (:t, :c, :p, 'PENDING', :u, :u)""")
                    .param("t", tenant()).param("c", candidate).param("p", PURPOSE).param("u", user()).update();
        }
        audit.record(new BusinessAction("REFERRAL_SUBMIT", "rec", "referral", id, o.legalEntityId(),
                Map.of("opening", o.id().toString())));
        return mine(Set.of(referrer)).stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    /** ESS: the caller's referrals with a coarse stage only. */
    @RecTransactional(readOnly = true)
    public List<MyReferral> mine() {
        Set<UUID> mine = authz.scopeFor(RecruitmentPermissions.REFERRAL_SUBMIT, clock.today()).employmentIds();
        return mine.isEmpty() ? List.of() : mine(mine);
    }

    private List<MyReferral> mine(Set<UUID> employments) {
        return db.jdbc().sql("""
                        select r.id, c.full_name, o.title_vi, r.submitted_at, r.status, a.status, r.bonus_amount
                          from rec.referral r
                          join rec.candidate c on c.tenant_id = r.tenant_id and c.id = r.candidate_id
                          join rec.job_opening o on o.tenant_id = r.tenant_id and o.id = r.job_opening_id
                          left join rec.application a on a.tenant_id = r.tenant_id and a.referral_id = r.id
                         where r.tenant_id = :t and r.referrer_employment_id in (:e)
                         order by r.submitted_at desc""")
                .param("t", tenant()).param("e", employments)
                .query((rs, n) -> new MyReferral(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant(), stage(rs.getString(5), rs.getString(6)),
                        rs.getBigDecimal(7)))
                .list();
    }

    /** Coarse stage for the referrer: never the evaluation or the reason. */
    static String stage(String referral, String application) {
        return switch (referral) {
            case "SUBMITTED", "CONSENT_PENDING" -> "SUBMITTED";
            case "IN_PROCESS" -> application == null || List.of("ACTIVE", "ON_HOLD", "OFFERED", "READY_TO_HIRE")
                    .contains(application) ? "IN_PROCESS" : "CLOSED";
            case "HIRED" -> "HIRED";
            case "QUALIFIED", "BONUS_INSTRUCTED" -> "BONUS_PENDING";
            case "BONUS_PAID" -> "BONUS_PAID";
            default -> "CLOSED";
        };
    }

    // ================================================================================================ HR

    @RecTransactional(readOnly = true)
    public List<ReferralView> list(String status) {
        return db.jdbc().sql(VIEW_SQL + " where r.tenant_id = :t and (cast(:s as text) is null or r.status = :s)"
                        + " order by r.submitted_at desc limit 500")
                .param("t", tenant()).param("s", status).query(this::view).list().stream()
                .filter(v -> authz.can(RecruitmentPermissions.REFERRAL_VIEW, target(v.jobOpeningId()))).toList();
    }

    @RecTransactional(readOnly = true)
    public ReferralView get(UUID id) {
        return referral(id, RecruitmentPermissions.REFERRAL_VIEW);
    }

    /**
     * HR opens the application of a referred candidate once the SaaS registry holds the candidate's consent (or the
     * application-processing consent); fails closed with 409 {@code consent-missing}.
     */
    @RecTransactional
    public ReferralView accept(UUID id) {
        ReferralView r = referral(id, RecruitmentPermissions.REFERRAL_UPDATE);
        if (!List.of("SUBMITTED", "CONSENT_PENDING").contains(r.status())) {
            throw ApiException.conflict("referral-not-pending", "The referral is " + r.status());
        }
        ConsentChecks checks = consents.getIfAvailable();
        Instant now = clock.now();
        boolean consent = checks != null && (checks.hasConsent(tenant(), CandidateCipher.SUBJECT_TYPE,
                r.candidateId(), PURPOSE, now) || checks.hasConsent(tenant(), CandidateCipher.SUBJECT_TYPE,
                r.candidateId(), "APPLICATION_PROCESSING", now));
        if (!consent) {
            throw ApiException.conflict("consent-missing",
                    "The referred person has not given consent in the registry yet (BR-REC-059)");
        }
        // REC-INTEGRATE: the application row belongs to Dev2's pipeline slice; created here with the referral link.
        UUID app = db.jdbc().sql("""
                        select id from rec.application where tenant_id = :t and candidate_id = :c
                           and job_opening_id = :o""")
                .param("t", tenant()).param("c", r.candidateId()).param("o", r.jobOpeningId()).query(UUID.class)
                .optional().orElse(null);
        if (app == null) {
            db.jdbc().sql("""
                            insert into rec.application (tenant_id, candidate_id, job_opening_id, source_channel,
                                   referral_id, created_by, updated_by)
                            values (:t, :c, :o, 'REFERRAL', :r, :u, :u)""")
                    .param("t", tenant()).param("c", r.candidateId()).param("o", r.jobOpeningId()).param("r", id)
                    .param("u", user()).update();
        } else {
            db.jdbc().sql("""
                            update rec.application set referral_id = coalesce(referral_id, :r), updated_by = :u
                             where tenant_id = :t and id = :a""")
                    .param("t", tenant()).param("a", app).param("r", id).param("u", user()).update();
        }
        db.jdbc().sql("""
                        update rec.candidate_consent_ref set cached_status = 'GIVEN', legal_basis_code =
                               coalesce(legal_basis_code, 'CONSENT_REGISTRY'), given_at = coalesce(given_at, now()),
                               synced_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and candidate_id = :c and purpose_code = :p
                           and cached_status = 'PENDING'""")
                .param("t", tenant()).param("c", r.candidateId()).param("p", PURPOSE).param("u", user()).update();
        setStatus(id, "IN_PROCESS", null);
        return get(id);
    }

    @RecTransactional
    public ReferralView reject(UUID id, String reason) {
        ReferralView r = referral(id, RecruitmentPermissions.REFERRAL_UPDATE);
        if (blank(reason)) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        if (!List.of("SUBMITTED", "CONSENT_PENDING", "IN_PROCESS").contains(r.status())) {
            throw ApiException.conflict("referral-closed", "The referral is " + r.status());
        }
        setStatus(id, "REJECTED", reason.strip());
        return get(id);
    }

    /** DAYS_AFTER_START programmes: qualifies the hires that stayed long enough (daily, or on demand). */
    @RecTransactional
    public int qualifyDue(LocalDate asOf) {
        List<UUID> due = db.jdbc().sql("""
                        select r.id from rec.referral r
                          join rec.referral_program p on p.tenant_id = r.tenant_id and p.id = r.referral_program_id
                          join rec.application a on a.tenant_id = r.tenant_id and a.referral_id = r.id
                          join rec.hire_handoff h on h.tenant_id = a.tenant_id and h.application_id = a.id
                         where r.tenant_id = :t and r.status = 'HIRED' and p.qualifying_condition = 'DAYS_AFTER_START'
                           and h.people_status = 'ACCEPTED' and h.started_on is not null
                           and h.started_on + p.qualifying_days <= :d""")
                .param("t", tenant()).param("d", asOf).query(UUID.class).list();
        due.forEach(id -> qualify(id, asOf));
        return due.size();
    }

    // ================================================================================================ outcomes

    /** People's outcomes of the referred hire, in the transaction that recorded them. */
    @EventListener
    public void on(HiringOutcome o) {
        Optional<Row> found = db.jdbc().sql("""
                        select r.id, r.status, p.qualifying_condition from rec.application a
                          join rec.referral r on r.tenant_id = a.tenant_id and r.id = a.referral_id
                          left join rec.referral_program p on p.tenant_id = r.tenant_id and p.id = r.referral_program_id
                         where a.tenant_id = :t and a.id = :a""")
                .param("t", tenant()).param("a", o.applicationId())
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).optional();
        if (found.isEmpty()) {
            return;
        }
        Row r = found.get();
        LocalDate date = o.date() == null ? clock.today() : o.date();
        switch (o.kind()) {
            case "ACCEPTED" -> {
                if (List.of("SUBMITTED", "CONSENT_PENDING", "IN_PROCESS").contains(r.status())) {
                    setStatus(r.id(), "HIRED", null);
                    if ("HIRED".equals(r.condition())) {
                        qualify(r.id(), clock.today());
                    }
                }
            }
            case "PROBATION_PASSED" -> {
                if ("HIRED".equals(r.status()) && "PASSED_PROBATION".equals(r.condition())) {
                    qualify(r.id(), date);
                }
            }
            case "PROBATION_FAILED", "TERMINATED", "CANCELLED", "WITHDRAWN" -> {
                if (List.of("SUBMITTED", "CONSENT_PENDING", "IN_PROCESS", "HIRED").contains(r.status())) {
                    setStatus(r.id(), "NOT_QUALIFIED", o.kind());
                }
            }
            default -> {
            }
        }
    }

    /** {@code pay.ReferralBonusPaid} (contract, GAP-051): the referral's bonus was paid. */
    public boolean bonusPaid(UUID referralId, LocalDate paidOn) {
        return db.jdbc().sql("""
                        update rec.referral set status = 'BONUS_PAID', bonus_paid_at = :at, updated_at = now(),
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'BONUS_INSTRUCTED'""")
                .param("t", tenant()).param("id", referralId)
                .param("at", java.sql.Timestamp.from((paidOn == null ? clock.today() : paidOn)
                        .atStartOfDay(BusinessClock.VIETNAM).toInstant()))
                .update() == 1;
    }

    private void qualify(UUID id, LocalDate on) {
        Map<String, Object> r = db.jdbc().sql("""
                        select r.referrer_employment_id, p.code, p.component_code, p.bonus_amount, p.currency_code,
                               q.legal_entity_id, q.org_unit_id, q.id as requisition_id, o.id as opening_id
                          from rec.referral r
                          join rec.referral_program p on p.tenant_id = r.tenant_id and p.id = r.referral_program_id
                          join rec.job_opening o on o.tenant_id = r.tenant_id and o.id = r.job_opening_id
                          join rec.requisition q on q.tenant_id = o.tenant_id and q.id = o.requisition_id
                         where r.tenant_id = :t and r.id = :id""")
                .param("t", tenant()).param("id", id).query().singleRow();
        BigDecimal amount = (BigDecimal) r.get("bonus_amount");
        String currency = (String) r.get("currency_code");
        UUID le = (UUID) r.get("legal_entity_id");
        db.jdbc().sql("""
                        update rec.referral set status = 'QUALIFIED', qualified_at = now(), bonus_amount = :b,
                               currency_code = :cur, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("b", amount).param("cur", currency).update();
        if (amount.signum() == 0) {
            return;
        }
        UUID eventId = outbox.publish(new ReferralBonusInstructed(tenant(), le, id,
                (UUID) r.get("referrer_employment_id"), (String) r.get("code"), (String) r.get("component_code"),
                amount, currency, on));
        db.jdbc().sql("""
                        update rec.referral set status = 'BONUS_INSTRUCTED', payroll_instruction_id = :e,
                               updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("e", eventId).update();
        db.jdbc().sql("""
                        insert into rec.recruitment_cost (tenant_id, category, amount, currency_code, incurred_on,
                               legal_entity_id, org_unit_id, requisition_id, job_opening_id, referral_id,
                               source_channel, description)
                        values (:t, 'REFERRAL_BONUS', :a, :cur, :d, :le, :ou, :rq, :op, :r, 'REFERRAL',
                                'Thưởng giới thiệu')
                        on conflict do nothing""")
                .param("t", tenant()).param("a", amount).param("cur", currency).param("d", on).param("le", le)
                .param("ou", r.get("org_unit_id")).param("rq", r.get("requisition_id"))
                .param("op", r.get("opening_id")).param("r", id).update();
    }

    // ================================================================================================ internals

    private record Row(UUID id, String status, String condition) {
    }

    private record Opening(UUID id, String status, UUID legalEntityId, UUID orgUnitId) {
    }

    private UUID referrer(UUID requested) {
        Set<UUID> mine = authz.scopeFor(RecruitmentPermissions.REFERRAL_SUBMIT, clock.today()).employmentIds();
        if (mine.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "no-employment",
                    "Referrals are submitted by employees for their own employment");
        }
        if (requested != null) {
            if (!mine.contains(requested)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "not-your-employment", "Not your employment");
            }
            return requested;
        }
        if (mine.size() > 1) {
            throw ApiException.unprocessable("referrer-employment-required",
                    "You have several employments: choose the one referring");
        }
        return mine.iterator().next();
    }

    private Optional<Opening> opening(UUID id) {
        return db.jdbc().sql("""
                        select o.id, o.status, q.legal_entity_id, q.org_unit_id from rec.job_opening o
                          join rec.requisition q on q.tenant_id = o.tenant_id and q.id = o.requisition_id
                         where o.tenant_id = :t and o.id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new Opening(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class))).optional();
    }

    /** The first ACTIVE programme valid today whose eligibility covers the opening and excludes not the referrer. */
    private Optional<UUID> programFor(Opening o, UUID referrer) {
        List<Object[]> rows = db.jdbc().sql("""
                        select id, eligibility::text, exclusions::text from rec.referral_program
                         where tenant_id = :t and status = 'ACTIVE' and valid_from <= :d
                           and (valid_to is null or valid_to > :d) order by valid_from desc, code""")
                .param("t", tenant()).param("d", clock.today())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)})
                .list();
        for (Object[] p : rows) {
            JsonNode elig = json.readTree((String) p[1]);
            JsonNode excl = json.readTree((String) p[2]);
            if (listed(elig, "orgUnitIds", o.orgUnitId()) && listed(elig, "jobOpeningIds", o.id())
                    && !contains(excl, "employmentIds", referrer)) {
                return Optional.of((UUID) p[0]);
            }
        }
        return Optional.empty();
    }

    /** An absent or empty list means "all". */
    private static boolean listed(JsonNode n, String field, UUID id) {
        JsonNode list = n.get(field);
        return list == null || !list.isArray() || list.isEmpty() || contains(n, field, id);
    }

    private static boolean contains(JsonNode n, String field, UUID id) {
        JsonNode list = n.get(field);
        if (list == null || !list.isArray() || id == null) {
            return false;
        }
        for (JsonNode e : list) {
            if (id.toString().equals(e.asString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * REC-INTEGRATE: candidate profiles belong to Dev2's slice. The referred person is matched by the e-mail blind
     * index (kind {@code email}, lower case) else created minimal (names + contacts under the candidate key).
     */
    private UUID findOrCreateCandidate(SubmitCommand c) {
        String email = blank(c.email()) ? null : c.email().strip().toLowerCase();
        String phone = blank(c.phone()) ? null : c.phone().replaceAll("[^0-9+]", "");
        byte[] emailBidx = cipher.blindIndex(tenant(), "email", email);
        if (emailBidx != null) {
            Optional<UUID> existing = db.jdbc().sql("""
                            select id from rec.candidate where tenant_id = :t and email_bidx = :b and status = 'ACTIVE'
                             order by created_at limit 1""")
                    .param("t", tenant()).param("b", emailBidx).query(UUID.class).optional();
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        UUID id = vn.yourhrm.shared.common.id.Ids.newId();
        Sealed e = cipher.encrypt(tenant(), id, "candidate.email_enc", email);
        Sealed p = cipher.encrypt(tenant(), id, "candidate.phone_enc", phone);
        int keyVersion = e != null ? e.keyVersion() : p != null ? p.keyVersion() : 1;
        db.jdbc().sql("""
                        insert into rec.candidate (tenant_id, id, family_name, given_name, full_name, email_enc,
                               email_bidx, phone_enc, phone_bidx, phone_last4, subject_key_version, source_channel,
                               created_by, updated_by)
                        values (:t, :id, :fam, :giv, :full, :ee, :eb, :pe, :pb, :p4, :kv, 'REFERRAL', :u, :u)""")
                .param("t", tenant()).param("id", id).param("fam", c.familyName()).param("giv", c.givenName())
                .param("full", c.fullName().strip()).param("ee", e == null ? null : e.ciphertext())
                .param("eb", emailBidx).param("pe", p == null ? null : p.ciphertext())
                .param("pb", cipher.blindIndex(tenant(), "phone", phone))
                .param("p4", phone == null ? null : CandidateCipher.last4(phone)).param("kv", keyVersion)
                .param("u", user()).update();
        return id;
    }

    private void setStatus(UUID id, String status, String reason) {
        db.jdbc().sql("""
                        update rec.referral set status = :s, not_qualified_reason = coalesce(:r, not_qualified_reason),
                               updated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("s", status).param("r", reason).param("u", user())
                .update();
    }

    private ReferralView referral(UUID id, String permission) {
        ReferralView v = db.jdbc().sql(VIEW_SQL + " where r.tenant_id = :t and r.id = :id").param("t", tenant())
                .param("id", id).query(this::view).optional()
                .orElseThrow(() -> ApiException.notFound("Referral", id));
        if (!authz.can(permission, target(v.jobOpeningId()))) {
            throw ApiException.notFound("Referral", id);
        }
        return v;
    }

    private AuthorizationTarget target(UUID openingId) {
        return opening(openingId).map(o -> o.orgUnitId() == null ? AuthorizationTarget.tenant()
                : (AuthorizationTarget) new AuthorizationTarget.OrgUnit(o.orgUnitId())).orElse(AuthorizationTarget.tenant());
    }

    private static final String PROGRAM_SQL = """
            select id, code, name, bonus_amount, currency_code, component_code, qualifying_condition, qualifying_days,
                   eligibility::text, exclusions::text, valid_from, valid_to, status from rec.referral_program""";

    private static ProgramView program(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ProgramView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                rs.getString(5), rs.getString(6), rs.getString(7), (Integer) rs.getObject(8), rs.getString(9),
                rs.getString(10), rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class),
                rs.getString(13));
    }

    private static final String VIEW_SQL = """
            select r.id, r.referral_program_id, p.code, r.referrer_employment_id, r.candidate_id, c.full_name,
                   r.job_opening_id, o.title_vi, a.id, a.status, r.status, r.submitted_at, r.qualified_at,
                   r.bonus_amount, r.payroll_instruction_id, r.bonus_paid_at, r.not_qualified_reason,
                   r.relationship_code
              from rec.referral r
              join rec.candidate c on c.tenant_id = r.tenant_id and c.id = r.candidate_id
              join rec.job_opening o on o.tenant_id = r.tenant_id and o.id = r.job_opening_id
              left join rec.referral_program p on p.tenant_id = r.tenant_id and p.id = r.referral_program_id
              left join rec.application a on a.tenant_id = r.tenant_id and a.referral_id = r.id""";

    private ReferralView view(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ReferralView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6),
                rs.getObject(7, UUID.class), rs.getString(8), rs.getObject(9, UUID.class), rs.getString(10),
                rs.getString(11), ts(rs.getTimestamp(12)), ts(rs.getTimestamp(13)), rs.getBigDecimal(14),
                rs.getObject(15, UUID.class), ts(rs.getTimestamp(16)), rs.getString(17), rs.getString(18));
    }

    private static Instant ts(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
