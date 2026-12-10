package vn.yourhrm.people.internal.application.contract;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.internal.application.assignment.EmploymentFacts;
import vn.yourhrm.people.internal.application.assignment.EmploymentFacts.Employment;
import vn.yourhrm.people.internal.application.salary.SalaryPublisher;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.salary.SalaryRow;
import vn.yourhrm.people.internal.infra.salary.SalaryStore;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The contract is the source of the probation pay (BR-PPL-051, BR-PAY-022/024; review 2026-12-07 Q1, decision PPL-Q1).
 * Payroll reads only {@code hr.salary_record.probation_pct} and applies it to the whole validity of a version, so
 * People keeps the salary line in step with the probation of the employment's contract:
 * <ol>
 *   <li><b>Probation window</b> (contract start .. last probation day): every version carries the contract's
 *       {@code probation_pay_pct} (or, when the contract states none, the % of the version in force on the contract
 *       start). A version that differs is corrected ({@code auto_origin = PROBATION_PAY}); one that starts before the
 *       contract is split on the contract start.</li>
 *   <li><b>End of probation</b>: no version carries a probation % after the last probation day. The version in force
 *       on the day after is split there, the new part at 100 % ({@code auto_origin = PROBATION_END}, action
 *       ADJUSTMENT, reason PROBATION_END, issued by the PROBATION_RESULT decision when one is recorded, else by the
 *       document of the split version); later versions with a % are corrected the same way.</li>
 *   <li><b>Cancelled contract</b>: a PROBATION_END version written for a contract that is CANCELLED or SUPERSEDED
 *       is corrected back to the % of the version before it.</li>
 * </ol>
 * The probation is the one of the latest signed contract (ACTIVE, SUSPENDED, EXPIRED, TERMINATED) with probation; its
 * last day is the agreed end, or the day of an early confirmation ({@code probation_ended_on}). Nothing is written
 * after a FAIL result, nor when the employment ends on or before the last probation day.
 *
 * <p>Idempotent: a second run on unchanged data writes nothing, so it is called after every change that can move
 * the probation (signing, early confirmation, cancellation). Versions are never updated (bi-temporal): corrections
 * supersede the old version, splits close it, as in the salary change flow. Each new version publishes
 * {@code people.SalaryChanged} (CHANGE for a split, CORRECTION for a correction) when in force; future versions are
 * published by the salary daily job on their date. Runs in the caller's People transaction; no permission check.
 */
@Component
public class ProbationPaySync {

    public static final String PROBATION_PAY = "PROBATION_PAY";
    public static final String PROBATION_END = "PROBATION_END";

    /** The probation that drives the pay: {@code lastDay} inclusive; {@code pct} null when the contract states none. */
    record Probation(UUID contractId, String contractNo, LocalDate start, LocalDate lastDay, BigDecimal pct,
            String result, UUID resultDecisionId) {
    }

    /** What one run changed (counts of corrected / split versions). */
    public record Outcome(int corrected, int split) {

        public boolean changed() {
            return corrected + split > 0;
        }
    }

    private final HrDb db;
    private final SalaryStore store;
    private final SalaryPublisher publisher;
    private final EmploymentFacts employments;
    private final AuditLog audit;

    public ProbationPaySync(HrDb db, SalaryStore store, SalaryPublisher publisher, EmploymentFacts employments,
            AuditLog audit) {
        this.db = db;
        this.store = store;
        this.publisher = publisher;
        this.employments = employments;
        this.audit = audit;
    }

    @HrTransactional
    public Outcome sync(UUID employmentId) {
        Optional<Employment> found = employments.find(employmentId);
        if (found.isEmpty() || "CANCELLED".equals(found.get().status()) || store.line(employmentId).isEmpty()) {
            return new Outcome(0, 0);
        }
        Employment emp = found.get();
        int[] n = new int[2];
        revertCancelled(emp, n);
        Optional<Probation> p = probation(employmentId);
        if (p.isPresent() && !"FAIL".equals(p.get().result())) {
            Probation pr = p.get();
            BigDecimal pct = pr.pct() != null ? pr.pct() : store.line(employmentId).stream()
                    .filter(v -> v.covers(pr.start())).map(SalaryRow::probationPct).filter(Objects::nonNull)
                    .findFirst().orElse(null);
            if (pct != null) {
                alignWindow(emp, pr, pct, n);
            }
            if (emp.endDate() == null || emp.endDate().isAfter(pr.lastDay())) {
                endProbation(emp, pr, n);
            }
        }
        return new Outcome(n[0], n[1]);
    }

    /** Step 1: the versions of the probation window carry {@code pct}. */
    private void alignWindow(Employment emp, Probation p, BigDecimal pct, int[] n) {
        for (SalaryRow v : store.line(emp.id())) {
            boolean overlaps = !v.validFrom().isAfter(p.lastDay()) && (v.validTo() == null || v.validTo().isAfter(p.start()));
            if (!overlaps || same(v.probationPct(), pct)) {
                continue;
            }
            if (v.validFrom().isBefore(p.start())) {
                SalaryRow part = v.withProbation(Ids.newId(), pct, PROBATION_PAY, p.contractId(), "ADJUSTMENT",
                        PROBATION_PAY, v.decisionId(), v.contractAppendixId(), null).withPeriod(p.start(), v.validTo());
                split(emp, v, part, n);
            } else {
                SalaryRow fixed = v.withProbation(Ids.newId(), pct, PROBATION_PAY, p.contractId(), v.actionCode(),
                        v.reasonCode(), v.decisionId(), v.contractAppendixId(), null);
                correct(emp, v, fixed, PROBATION_PAY + ": probation pay of contract " + p.contractNo(), n);
            }
        }
    }

    /** Step 2: nothing carries a probation % after the last probation day. */
    private void endProbation(Employment emp, Probation p, int[] n) {
        LocalDate full = p.lastDay().plusDays(1);
        UUID decision = p.resultDecisionId();
        for (SalaryRow v : store.line(emp.id())) {
            if (v.probationPct() == null || (v.validTo() != null && !v.validTo().isAfter(full))) {
                continue;
            }
            if (v.validFrom().isBefore(full)) {
                SalaryRow part = v.withProbation(Ids.newId(), null, PROBATION_END, p.contractId(), "ADJUSTMENT",
                        PROBATION_END, decision != null ? decision : v.decisionId(),
                        decision != null ? null : v.contractAppendixId(), null).withPeriod(full, v.validTo());
                split(emp, v, part, n);
            } else {
                SalaryRow fixed = v.withProbation(Ids.newId(), null, PROBATION_END, p.contractId(), v.actionCode(),
                        v.reasonCode(), v.decisionId(), v.contractAppendixId(), null);
                correct(emp, v, fixed, PROBATION_END + ": probation of contract " + p.contractNo() + " ended "
                        + p.lastDay(), n);
            }
        }
    }

    /** Step 3: full pay written for a contract that is no longer signed goes back to the % before it. */
    private void revertCancelled(Employment emp, int[] n) {
        List<SalaryRow> line = store.line(emp.id());
        for (SalaryRow v : line) {
            if (!PROBATION_END.equals(v.autoOrigin()) || v.originContractId() == null || live(v.originContractId())) {
                continue;
            }
            BigDecimal before = line.stream().filter(r -> v.validFrom().equals(r.validTo()))
                    .map(SalaryRow::probationPct).findFirst().orElse(null);
            if (before == null) {
                continue;
            }
            SalaryRow fixed = v.withProbation(Ids.newId(), before, null, null, v.actionCode(), v.reasonCode(),
                    v.decisionId(), v.contractAppendixId(), null);
            correct(emp, v, fixed, "PROBATION_CONTRACT_CANCELLED: the contract of this probation end was cancelled", n);
        }
    }

    private void split(Employment emp, SalaryRow v, SalaryRow part, int[] n) {
        store.replace(v.id(), null, v.withId(Ids.newId()).withPeriod(v.validFrom(), part.validFrom()));
        store.insert(part);
        n[1]++;
        audited(emp, part, "SPLIT", v.id());
        publisher.publishIfDue(emp, part, "CHANGE", v.id());
    }

    private void correct(Employment emp, SalaryRow v, SalaryRow fixed, String reason, int[] n) {
        store.replace(v.id(), reason, fixed);
        n[0]++;
        audited(emp, fixed, "CORRECTION", v.id());
        publisher.publishIfDue(emp, fixed, "CORRECTION", v.id());
    }

    private void audited(Employment emp, SalaryRow row, String kind, UUID previous) {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("employmentId", emp.id().toString());
        d.put("kind", kind);
        d.put("previousRecordId", previous.toString());
        d.put("validFrom", row.validFrom().toString());
        if (row.autoOrigin() != null) {
            d.put("autoOrigin", row.autoOrigin());
        }
        if (row.originContractId() != null) {
            d.put("contractId", row.originContractId().toString());
        }
        d.put("purpose", "PROBATION_PAY_SYNC");
        audit.record(new BusinessAction("SYNC_PROBATION_PAY", "hr", "salary_record", row.id(), emp.legalEntityId(), d));
    }

    private Optional<Probation> probation(UUID employmentId) {
        return db.jdbc().sql("select c.id, c.contract_no, c.start_date, " + ContractExpiryService.PROBATION_END
                        + """
                         as last_day, c.probation_pay_pct, c.probation_result, c.probation_result_decision_id
                          from hr.contract c
                         where c.tenant_id = :t and c.employment_id = :e
                           and c.status in ('ACTIVE','SUSPENDED','EXPIRED','TERMINATED')
                           and (c.contract_type_code = 'PROBATION' or coalesce(c.probation_days, 0) > 0)
                         order by c.start_date desc, c.created_at desc limit 1""")
                .param("t", TenantContext.current().tenantId()).param("e", employmentId)
                .query((rs, i) -> new Probation(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), rs.getBigDecimal(5),
                        rs.getString(6), rs.getObject(7, UUID.class)))
                .optional().filter(p -> p.lastDay() != null);
    }

    private boolean live(UUID contractId) {
        return db.jdbc().sql("""
                        select exists (select 1 from hr.contract where tenant_id = :t and id = :id
                                          and status not in ('CANCELLED','SUPERSEDED','DRAFT'))""")
                .param("t", TenantContext.current().tenantId()).param("id", contractId).query(Boolean.class).single();
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
