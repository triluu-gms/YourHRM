package vn.yourhrm.people.internal.application.contract;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.ContractEvents.ProbationCompleted;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.contract.ContractRecords.ContractView;
import vn.yourhrm.people.internal.domain.contract.ContractType;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Probation result (BR-PPL-052, US-PPL-049; Labour Code Art. 27 [verify-legal]): recorded, by the last probation day
 * at the latest, with a PROBATION_RESULT decision, and published as {@code people.ProbationCompleted}.
 * <ul>
 *   <li>PASS after a probation agreement: the labour contract terms given with the result become a DRAFT contract
 *       starting the day after the probation (signed later); PASS of a probation clause: the contract simply
 *       continues.</li>
 *   <li>FAIL: the event is the hook of the separation flow (US-PPL-061), which opens the separation.</li>
 * </ul>
 * The result, its date and the decision are stored on the contract ({@code hr.contract.probation_result},
 * {@code probation_result_date}, {@code probation_result_decision_id}). A probation clause can be confirmed early with
 * PASS ({@code probation_ended_on}): the probation then ends that day and the salary line gets full pay from the next
 * day ({@link ProbationPaySync}, BR-PPL-051).
 */
@Service
public class ProbationService {

    public static final String PASS = "PASS";
    public static final String FAIL = "FAIL";

    /**
     * {@code nextContract}: PASS of a probation agreement only, the labour contract to draft. {@code endsOn}: PASS of a
     * probation clause only, the employer confirms the probation early and it ends on that day (on or after the result
     * date, before the agreed end); full pay from the next day (BR-PPL-051, decision PPL-Q1). Null = agreed end.
     */
    public record Result(String result, LocalDate resultDate, String signatoryName, String signatoryTitle,
            ContractTerms nextContract, LocalDate endsOn, String lateReason) {

        public Result(String result, LocalDate resultDate, String signatoryName, String signatoryTitle,
                ContractTerms nextContract, LocalDate endsOn) {
            this(result, resultDate, signatoryName, signatoryTitle, nextContract, endsOn, null);
        }

        public Result(String result, LocalDate resultDate, String signatoryName, String signatoryTitle,
                ContractTerms nextContract) {
            this(result, resultDate, signatoryName, signatoryTitle, nextContract, null, null);
        }
    }

    /** The probation appraisal of a contract, as the result screen needs it (PPL-P2C-07). */
    public record ProbationAppraisal(UUID id, String status, String recommendation, UUID decisionId, int version) {

        public boolean finalised() {
            return "FINALISED".equals(status);
        }
    }

    /**
     * What the probation-result screen starts from (PPL-P2C-07): how the result is recorded ({@code mode}: DIRECT on
     * the contract, APPRAISAL = locked to the recommendation of the finalised probation appraisal, BLOCKED while a
     * probation appraisal is open, RECORDED once done, NONE when the contract has no probation), whether it is late
     * (PASS with a reason only), and for a probation agreement the prefilled terms of the next labour contract
     * ({@code nextContractSource}: RECRUITMENT from the hire hand-off, else TENANT_DEFAULT).
     */
    public record ProbationDraft(UUID contractId, String contractNo, String contractTypeCode, boolean agreement,
            LocalDate probationEndDate, String probationResult, boolean late, String mode, String lockedResult,
            ProbationAppraisal appraisal, ContractTerms nextContract, String nextContractSource,
            boolean payTermsMasked, boolean ownProbation) {
    }

    public record Recorded(ContractView contract, UUID decisionId, String decisionNo, ContractView nextContract) {
    }

    private final HrDb db;
    private final ContractRecords records;
    private final ContractService contracts;
    private final DecisionService decisions;
    private final HrOutbox outbox;
    private final BusinessClock clock;
    private final ProbationPaySync probationPay;
    private final AuditLog audit;
    private final AuthorizationService authz;
    private final Settings settings;

    public ProbationService(HrDb db, ContractRecords records, ContractService contracts, DecisionService decisions,
            HrOutbox outbox, BusinessClock clock, ProbationPaySync probationPay, AuditLog audit,
            AuthorizationService authz, Settings settings) {
        this.audit = audit;
        this.authz = authz;
        this.settings = settings;
        this.probationPay = probationPay;
        this.db = db;
        this.records = records;
        this.contracts = contracts;
        this.decisions = decisions;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** HR records the result on the contract (no probation appraisal, PPL-P2C-07 item 3). */
    @HrTransactional
    public Recorded record(UUID contractId, Result r) {
        return record(contractId, r, false);
    }

    /**
     * {@code fromAppraisal}: the result comes from the finalised probation appraisal ({@code hr.appraisal.update});
     * otherwise a probation appraisal of the contract that is open blocks it (409 {@code probation-appraisal-open})
     * and a finalised one locks it to its own path (409 {@code probation-appraisal-finalised}).
     */
    @HrTransactional
    public Recorded record(UUID contractId, Result r, boolean fromAppraisal) {
        ContractView c = records.require(contractId);
        if (!fromAppraisal) {
            contracts.requireScope(PeoplePermissions.CONTRACT_UPDATE, c);
        }
        if (!PASS.equals(r.result()) && !FAIL.equals(r.result())) {
            throw ApiException.unprocessable("invalid-probation-result", "The result is PASS or FAIL");
        }
        if (!c.hasProbation()) {
            throw ApiException.unprocessable("no-probation", "Contract " + c.contractNo() + " has no probation");
        }
        if (ownProbation(c)) {
            throw ApiException.unprocessable("own-probation", "Nobody records their own probation result");
        }
        if (!fromAppraisal) {
            ProbationAppraisal pa = appraisal(c.id());
            if (pa != null && pa.finalised()) {
                throw ApiException.conflict("probation-appraisal-finalised", "The probation appraisal is finalised: "
                        + "the result follows its recommendation (" + pa.recommendation() + "); cancel the appraisal "
                        + "to record another result");
            }
            if (pa != null) {
                throw ApiException.conflict("probation-appraisal-open", "The probation is being appraised: finalise "
                        + "or cancel the probation appraisal first");
            }
        }
        LocalDate date = r.resultDate() != null ? r.resultDate() : clock.today();
        boolean late = date.isAfter(c.probationEndDate());
        boolean agreement = c.type() == ContractType.PROBATION;
        boolean expiredAgreement = late && agreement && "EXPIRED".equals(c.status());
        if (!"ACTIVE".equals(c.status()) && !expiredAgreement) {
            throw ApiException.unprocessable("invalid-status-transition", "The probation result is recorded on a "
                    + "signed contract in force; " + c.contractNo() + " is " + c.status());
        }
        if (c.probationResult() != null) {
            throw ApiException.conflict("probation-result-recorded", "The probation result of " + c.contractNo()
                    + " is already recorded (" + c.probationResult() + ")");
        }
        String lateReason = r.lateReason() == null ? null : r.lateReason().strip();
        if (late && FAIL.equals(r.result())) {
            throw ApiException.unprocessable("probation-result-late", "A failed probation is notified by the end of "
                    + "the probation (" + c.probationEndDate() + ", BR-PPL-052); the employee kept working, so ending "
                    + "the contract now needs an ordinary termination ground");
        }
        if (late && (lateReason == null || lateReason.isEmpty() || lateReason.length() > 500)) {
            throw ApiException.unprocessable("late-reason-required", "The probation ended on " + c.probationEndDate()
                    + ": a late PASS needs its reason (1..500 characters)");
        }
        if (late && r.endsOn() != null) {
            throw ApiException.unprocessable("invalid-early-end", "The probation is already over");
        }
        if (late && date.isAfter(clock.today())) {
            throw ApiException.unprocessable("invalid-result-date", "The result date is in the future");
        }
        if (date.isBefore(c.startDate())) {
            throw ApiException.unprocessable("invalid-result-date", "The result date is before the probation start");
        }
        if (FAIL.equals(r.result()) && r.nextContract() != null) {
            throw ApiException.unprocessable("invalid-next-contract", "No next contract after a failed probation");
        }
        if (PASS.equals(r.result()) && !agreement && r.nextContract() != null) {
            throw ApiException.unprocessable("invalid-next-contract",
                    "A probation clause passes into its own contract; no next contract is drafted");
        }
        if (PASS.equals(r.result()) && agreement && r.nextContract() == null) {
            throw ApiException.unprocessable("next-contract-required",
                    "A passed probation agreement leads to a labour contract: give its terms (BR-PPL-052)");
        }
        LocalDate lastDay = c.probationEndDate();
        if (r.endsOn() != null) {
            if (!PASS.equals(r.result()) || agreement) {
                throw ApiException.unprocessable("invalid-early-end", "Only a passed probation clause can be "
                        + "confirmed early; a probation agreement ends with its own term");
            }
            if (r.endsOn().isBefore(date) || !r.endsOn().isBefore(c.probationEndDate())) {
                throw ApiException.unprocessable("invalid-early-end", "The early end must be on or after the result "
                        + "date and before the agreed end of the probation (" + c.probationEndDate() + ")");
            }
            lastDay = r.endsOn();
        }
        // Core calls first (ADR-0021): the decision number is drawn in Core's own transaction.
        DecisionService.Decision decision = decisions.issue(new DecisionService.Issue(c.legalEntityId(),
                "PROBATION_RESULT", c.employmentId(), lastDay.plusDays(1), r.signatoryName(),
                r.signatoryTitle(), null));
        int updated = db.jdbc().sql("""
                        update hr.contract set probation_result = :r, probation_result_date = :d,
                               probation_result_decision_id = :dec, probation_ended_on = :early,
                               probation_result_late_reason = :late, version = version + 1, updated_by = :actor
                         where tenant_id = :t and id = :id and version = :v and probation_result is null""")
                .param("r", r.result()).param("d", date).param("dec", decision.id()).param("early", r.endsOn())
                .param("late", late ? lateReason : null)
                .param("actor", TenantContext.current().userAccountId()).param("t", TenantContext.current().tenantId())
                .param("id", c.id()).param("v", c.version())
                .update();
        if (updated == 0) {
            throw ContractService.stale(c);
        }
        ContractView next = null;
        if (PASS.equals(r.result()) && agreement) {
            next = contracts.afterProbation(c, r.nextContract());
        }
        outbox.publish(new ProbationCompleted(TenantContext.current().tenantId(), c.legalEntityId(), c.personId(),
                c.employmentId(), lastDay.plusDays(1), c.id(), c.contractNo(), r.result(), date,
                lastDay, decision.id(), next == null ? null : next.id()));
        if (PASS.equals(r.result())) {
            probationPay.sync(c.employmentId()); // an early end moves full pay forward (BR-PPL-051)
        }
        if (late) {
            audit.record(new BusinessAction("PROBATION_RESULT_LATE", "hr", "contract", c.id(), c.legalEntityId(),
                    Map.of("result", r.result(), "resultDate", date.toString(), "probationEnd",
                            c.probationEndDate().toString(), "reason", lateReason, "decisionId",
                            decision.id().toString())));
        }
        return new Recorded(contracts.visible(records.require(contractId)), decision.id(), decision.decisionNo(),
                next == null ? null : contracts.visible(next));
    }

    /** The probation-result screen of a contract (PPL-P2C-07): mode, appraisal state, prefilled next contract. */
    @HrTransactional(readOnly = true)
    public ProbationDraft draft(UUID contractId) {
        ContractView c = records.require(contractId);
        contracts.requireScope(PeoplePermissions.CONTRACT_VIEW, c);
        if (!c.hasProbation()) {
            return new ProbationDraft(c.id(), c.contractNo(), c.contractTypeCode(), false, null, null, false, "NONE",
                    null, null, null, null, false, false);
        }
        boolean agreement = c.type() == ContractType.PROBATION;
        LocalDate today = clock.today();
        boolean late = c.probationResult() == null && today.isAfter(c.probationEndDate());
        ProbationAppraisal pa = appraisal(c.id());
        String mode;
        String locked = null;
        if (c.probationResult() != null) {
            mode = "RECORDED";
            locked = c.probationResult();
        } else if (pa != null && pa.finalised()) {
            mode = "APPRAISAL";
            locked = pa.recommendation();
        } else if (pa != null) {
            mode = "BLOCKED";
        } else {
            mode = "DIRECT";
        }
        ContractTerms next = null;
        String source = null;
        ContractView shown = contracts.visible(c);
        if (agreement && c.probationResult() == null) {
            LocalDate start = c.probationEndDate().plusDays(1);
            String[] expected = expectedFromHire(c.employmentId());
            String type;
            Integer months;
            if (expected != null) {
                type = expected[0];
                months = expected[1] == null ? null : Integer.valueOf(expected[1]);
                source = "RECRUITMENT";
            } else {
                Settings.Scope scope = new Settings.Scope(c.legalEntityId(), null);
                type = settings.stringValue(ContractKeys.SETTING_AFTER_PROBATION_TYPE, scope, today);
                months = (int) settings.longValue(ContractKeys.SETTING_AFTER_PROBATION_MONTHS, scope, today);
                source = "TENANT_DEFAULT";
            }
            LocalDate end = "INDEFINITE".equals(type) || months == null || months <= 0 ? null
                    : start.plusMonths(months).minusDays(1);
            next = new ContractTerms(type, start, end, null, c.signatoryName(), c.signatoryTitle(), null, null,
                    c.jobTitleId(), null, null, c.signatoryAuthorisationNo(), c.signatoryAuthorisationDate(),
                    shown.payTermsMasked() ? null : c.terms());
        }
        return new ProbationDraft(c.id(), c.contractNo(), c.contractTypeCode(), agreement, c.probationEndDate(),
                c.probationResult(), late, mode, locked, pa, next, source, shown.payTermsMasked(), ownProbation(c));
    }

    /** The live (not cancelled) probation appraisal of a contract, the latest; null when none. */
    ProbationAppraisal appraisal(UUID contractId) {
        return db.jdbc().sql("""
                        select id, status, recommendation, probation_decision_id, version from hr.appraisal
                         where tenant_id = :t and contract_id = :c and appraisal_type = 'PROBATION'
                           and status <> 'CANCELLED' order by created_at desc limit 1""")
                .param("t", TenantContext.current().tenantId()).param("c", contractId)
                .query((rs, n) -> new ProbationAppraisal(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getInt(5)))
                .optional().orElse(null);
    }

    /** The current user is the employee on probation (PPL-P2C-07 item 10). */
    private boolean ownProbation(ContractView c) {
        Set<UUID> mine = authz.scopeFor(PeoplePermissions.ESS_VIEW, clock.today()).employmentIds();
        if (mine.isEmpty()) {
            return false;
        }
        return db.jdbc().sql("""
                        select exists (select 1 from hr.employment where tenant_id = :t and id in (:ids)
                                        and person_id = :p)""")
                .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(mine))
                .param("p", c.personId()).query(Boolean.class).single();
    }

    /**
     * The contract type and term (months) agreed at hire for after the probation (PPL-P2C-07 item 4a, PPL-P2C-20):
     * the processed recruitment hand-off of this employment, first its offer's post-probation contract
     * ({@code postProbationContractTypeCode} / {@code postProbationTermMonths}), else the offer's contract when it is
     * a labour contract (not a probation one).
     */
    private String[] expectedFromHire(UUID employmentId) {
        return db.jdbc().sql("""
                        select coalesce(assignment ->> 'postProbationContractTypeCode', assignment ->> 'contractTypeCode'),
                               case when assignment ->> 'postProbationContractTypeCode' is not null
                                    then assignment ->> 'postProbationTermMonths'
                                    else assignment ->> 'contractTermMonths' end
                          from hr.hire_handoff where tenant_id = :t and employment_id = :e and status = 'PROCESSED'
                         order by processed_at desc nulls last limit 1""")
                .param("t", TenantContext.current().tenantId()).param("e", employmentId)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)}).optional()
                .filter(x -> x[0] != null && List.of("DEFINITE", "INDEFINITE").contains(x[0]))
                .orElse(null);
    }
}
