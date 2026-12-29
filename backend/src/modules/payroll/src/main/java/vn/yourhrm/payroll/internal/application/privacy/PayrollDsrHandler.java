package vn.yourhrm.payroll.internal.application.privacy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.payroll.api.PayrollRetentionPolicies;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPreferenceStore;
import vn.yourhrm.payroll.internal.infra.privacy.PayrollDsrStore;
import vn.yourhrm.payroll.internal.infra.privacy.PayrollDsrStore.Employment;
import vn.yourhrm.payroll.internal.infra.privacy.PayrollDsrStore.Section;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The data-subject-request handler of Payroll (BR-SAAS-081; module key {@code pay} of {@code fanout_status}).
 *
 * <p><b>Access / portability</b>: every Payroll record of the person, by person or through the person's employments:
 * the cached People facts, pay group and payment method, inputs, run snapshots and results (incl. history and
 * archive), retro, YTD, SI contributions and declarations, PIT withholding, commitments, finalisation and
 * certificates, loans, deductions, advances, final settlement, payslips and their delivery preference, bank payment
 * lines, cost allocation and, when the person is also a casual payee, that register. The person's own P3 values are
 * decrypted (tax code, SI number, account numbers, the casual payee's identifiers) through the same specs as the
 * tenant export ({@link PayExportContributors}). The payslip password is never exported: only whether it is set.
 *
 * <p><b>Erasure</b>: the payslip password is the only record no law requires and is cleared at once (payslips are then
 * e-mailed as a notice with an ESS link). Every other record is a payroll, tax, SI or accounting record the employer
 * must keep (Law on Accounting, Law on Tax Administration, SI law; {@code [verify-legal]}): it is kept in status
 * {@code RETAINED_LEGAL} until the latest end of the retention classes of {@link PayrollRetentionPolicies} (record
 * date = last period with a result, employment end). While an employment is live, or a retention parameter is
 * missing, the end is unknown (null). A retried request finds nothing more to clear and returns the same outcome.
 */
@Component
class PayrollDsrHandler implements DataSubjectRequestHandler {

    static final String CLEARED_PASSWORD = "pay.payslip_delivery_preference.pdf_password_enc";
    static final List<String> RETAINED = List.of("pay.run_employee / result_line (payroll results, payslips, YTD)",
            "pay.si_contribution / si_declaration_line (SI history)",
            "pay.pit_withholding / pit_finalisation / pit_certificate (PIT)",
            "pay.bank_payment_line (bank payment files)", "pay.loan / deduction_order / final_settlement",
            "pay.employee_pay_profile and People projections (ext_hr_*)");

    private final PayrollDsrStore store;
    private final PayExportContributors.SealedColumns sealed;
    private final PayslipPreferenceStore preferences;
    private final PayrollRetentionPolicies retention;
    private final ObjectProvider<AuditLog> audit;

    PayrollDsrHandler(PayrollDsrStore store, PayExportContributors.SealedColumns sealed,
            PayslipPreferenceStore preferences, PayrollRetentionPolicies retention, ObjectProvider<AuditLog> audit) {
        this.store = store;
        this.sealed = sealed;
        this.preferences = preferences;
        this.retention = retention;
        this.audit = audit;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public Set<String> subjectTypes() {
        return Set.of(ConsentChecks.PERSON);
    }

    @Override
    @PayTransactional(readOnly = true)
    public ExportPart export(Request request) {
        UUID person = request.subjectId();
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> ids = store.employmentsOfPerson(person).stream().map(Employment::employmentId).toList();
        Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
        for (Section s : PayrollDsrStore.SECTIONS) {
            List<Map<String, Object>> rows = store.rows(s, person, ids);
            if (rows.isEmpty()) {
                continue;
            }
            PayExportContributors.Spec spec = PayExportContributors.SPECS.get(s.table());
            if (spec != null) {
                rows = withClearValues(spec, tenant, rows);
            }
            if ("pay.payslip_delivery_preference".equals(s.table())) {
                rows = rows.stream().map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>(r);
                    m.put("passwordSet", r.get("password_set_at") != null);
                    return m;
                }).toList();
            }
            data.put(s.table(), rows);
        }
        Map<String, String> counts = new LinkedHashMap<>();
        counts.put("request", String.valueOf(request.requestRef()));
        data.forEach((k, v) -> counts.put(k, String.valueOf(v.size())));
        record("DSR_EXPORT", person, counts);
        if (data.isEmpty()) {
            return new ExportPart(NOT_APPLICABLE, Map.of(), null, List.of(), Instant.now());
        }
        return new ExportPart(DONE, data, null, List.of(), Instant.now());
    }

    /** The rows with the subject's own sealed values in clear, under the column name without {@code _enc}. */
    private List<Map<String, Object>> withClearValues(PayExportContributors.Spec spec, UUID tenant,
            List<Map<String, Object>> rows) {
        List<UUID> rowIds = rows.stream().map(r -> UUID.fromString(String.valueOf(r.get("id")))).toList();
        Map<UUID, Map<String, Object>> clear = sealed.values(spec, tenant, rowIds);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            Map<String, Object> c = clear.getOrDefault(UUID.fromString(String.valueOf(r.get("id"))), Map.of());
            spec.columns().keySet().forEach(col -> {
                String name = col.endsWith("_enc") ? col.substring(0, col.length() - 4) : col;
                m.put(name, c.get(col)); // null also when the subject key was destroyed
            });
            out.add(m);
        }
        return out;
    }

    @Override
    @PayTransactional
    public Outcome erase(Request request) {
        UUID person = request.subjectId();
        List<Employment> employments = store.employmentsOfPerson(person);
        boolean password = store.hasPayslipPassword(person);
        if (employments.isEmpty() && !password) {
            return new Outcome(NOT_APPLICABLE, null, null, List.of(), List.of(), null, Instant.now());
        }
        List<String> cleared = new ArrayList<>();
        if (password && preferences.clearPassword(person, "dsr:" + request.requestRef())) {
            cleared.add(CLEARED_PASSWORD);
        }
        String why = "Payroll, PIT, SI and accounting records kept under the Law on Accounting, the Law on Tax "
                + "Administration and the SI law [verify-legal]";
        LocalDate until = null;
        if (employments.isEmpty()) {
            Map<String, String> d = Map.of("request", String.valueOf(request.requestRef()),
                    "cleared", String.valueOf(cleared.size()));
            record("DSR_ERASE", person, d);
            return new Outcome(DONE, "PAYSLIP_PASSWORD", null, cleared, List.of(), null, Instant.now());
        }
        if (employments.stream().anyMatch(e -> e.live() && !"UNKNOWN".equals(e.status()))) {
            why += "; an employment is live: the retention runs from its end";
        } else {
            Optional<LocalDate> end = retainedUntil(employments);
            if (end.isPresent()) {
                until = end.get();
            } else {
                why += "; a retention parameter (RETENTION.*) or the employment end is missing: retention end unknown";
            }
        }
        Map<String, String> d = new LinkedHashMap<>();
        d.put("request", String.valueOf(request.requestRef()));
        d.put("passwordCleared", String.valueOf(!cleared.isEmpty()));
        d.put("retainedUntil", String.valueOf(until));
        record("DSR_ERASE", person, d);
        return new Outcome(RETAINED_LEGAL, "PAYROLL_RECORDS", until, cleared, RETAINED, why, Instant.now());
    }

    /** The latest retention end over every employment and class; empty when any of them is unknown. */
    private Optional<LocalDate> retainedUntil(List<Employment> employments) {
        LocalDate max = null;
        for (Employment e : employments) {
            LocalDate lastPeriod = store.lastResultPeriodEnd(List.of(e.employmentId()));
            LocalDate end = e.endDate();
            for (PayrollRetentionPolicies.Category c : PayrollRetentionPolicies.CATEGORIES) {
                LocalDate anchor = "EMPLOYMENT_END".equals(c.anchor()) ? end
                        : lastPeriod != null ? lastPeriod : end;
                if (anchor == null) {
                    return Optional.empty();
                }
                Optional<LocalDate> u = retention.retainedUntil(c.code(), e.legalEntityId(), anchor);
                if (u.isEmpty()) {
                    return Optional.empty();
                }
                max = max == null || u.get().isAfter(max) ? u.get() : max;
            }
        }
        return Optional.ofNullable(max);
    }

    private void record(String action, UUID person, Map<String, String> details) {
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new BusinessAction(action, "pay", "person", person, null, details));
        }
    }
}
