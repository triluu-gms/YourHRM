package vn.yourhrm.payroll.internal.application.retention;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollRetentionPolicies;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.run.ResultArchiveStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * Retention of payroll records and returns (US-PAY-113, BR-PAY-123; decision P16-06).
 *
 * <ul>
 * <li>The retention classes of payroll ({@link PayrollRetentionPolicies#CATEGORIES}) are published through the api for
 * the SaaS retention scheduler (not built yet). The number of years of each comes from the Legal Parameter Service
 * ({@code RETENTION.*}, at least 10 years under the Law on Accounting [verify-legal]); a missing value is
 * "unresolved" and the records are kept: nothing in payroll is ever purged on a default.</li>
 * <li>Result lines of frozen runs older than {@link #ARCHIVE_AFTER_MONTHS} months (D-03, ADR-0029 §6) are compacted
 * into {@code pay.result_archive} with a hash, before the monthly partition is dropped; the run screens read them
 * back from the archive ({@code RunService}). Archiving is tenant-wide ({@code pay.retention.archive}) until the
 * scheduler runs it as a job.</li>
 * </ul>
 */
@Service
public class PayrollRetentionService implements PayrollRetentionPolicies {

    /** D-03 / ADR-0029 §6: hot result lines are kept 36 months, then archived (design value, not a legal one). */
    public static final int ARCHIVE_AFTER_MONTHS = 36;
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    public record ArchiveResult(LocalDate beforeMonth, int runs, int employees) {
    }

    private final ObjectProvider<LegalParameters> legal;
    private final ResultArchiveStore archive;
    private final AuthorizationService authz;
    private final ObjectProvider<AuditLog> audit;

    PayrollRetentionService(ObjectProvider<LegalParameters> legal, ResultArchiveStore archive,
            AuthorizationService authz, ObjectProvider<AuditLog> audit) {
        this.legal = legal;
        this.archive = archive;
        this.authz = authz;
        this.audit = audit;
    }

    @Override
    public List<Policy> policies(UUID legalEntityId, LocalDate asOf) {
        LocalDate on = asOf == null ? LocalDate.now(VN) : asOf;
        LegalParameters lps = legal.getIfAvailable();
        List<Policy> out = new ArrayList<>();
        for (Category c : CATEGORIES) {
            Integer years = null;
            if (lps != null) {
                try {
                    years = lps.value(c.paramKey(), new LegalParameters.Scope(legalEntityId, null), on)
                            .map(LegalParameters.Value::asInt).orElse(null);
                } catch (RuntimeException e) {
                    years = null; // a malformed value is unresolved: keep the records
                }
            }
            out.add(new Policy(c.code(), c.paramKey(), years, years != null, c.anchor(), c.action(),
                    c.archiveAfterMonths(), c.descriptionVi(), c.descriptionEn()));
        }
        return out;
    }

    @Override
    public Optional<LocalDate> retainedUntil(String category, UUID legalEntityId, LocalDate anchorDate) {
        return policies(legalEntityId, anchorDate).stream().filter(p -> p.category().equals(category))
                .findFirst().filter(Policy::resolved).map(p -> anchorDate.plusYears(p.years()));
    }

    /** The policies as the user sees them (permission on the legal entity, hidden = 404). */
    public List<Policy> view(UUID legalEntityId, LocalDate asOf) {
        if (legalEntityId != null && !authz.can(PayrollPermissions.RETENTION_VIEW,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
        return policies(legalEntityId, asOf);
    }

    /**
     * Archives the result lines of every frozen run of a period before {@code beforeMonth}, which must be at least
     * {@link #ARCHIVE_AFTER_MONTHS} months back. Idempotent.
     */
    @PayTransactional
    public ArchiveResult archive(LocalDate beforeMonth) {
        if (!authz.can(PayrollPermissions.RETENTION_ARCHIVE, new AuthorizationTarget.Tenant())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Archiving needs "
                    + PayrollPermissions.RETENTION_ARCHIVE + " for the whole tenant");
        }
        LocalDate latest = LocalDate.now(VN).withDayOfMonth(1).minusMonths(ARCHIVE_AFTER_MONTHS);
        LocalDate before = beforeMonth == null ? latest : beforeMonth.withDayOfMonth(1);
        if (before.isAfter(latest)) {
            throw ApiException.unprocessable("archive-too-recent", "Result lines are archived after "
                    + ARCHIVE_AFTER_MONTHS + " months: the month must be on or before " + latest);
        }
        return archiveBefore(before);
    }

    /**
     * The nightly job's archiving (BR-PAY-123, P21-02): every frozen run older than {@link #ARCHIVE_AFTER_MONTHS}
     * months as of {@code today}, as the system (no user permission). Idempotent.
     */
    @PayTransactional
    public ArchiveResult archiveDue(LocalDate today) {
        return archiveBefore(today.withDayOfMonth(1).minusMonths(ARCHIVE_AFTER_MONTHS));
    }

    private ArchiveResult archiveBefore(LocalDate before) {
        int runs = 0;
        int employees = 0;
        for (UUID run : archive.runsToArchive(before)) {
            employees += archive.archive(run);
            runs++;
        }
        AuditLog log = audit.getIfAvailable();
        if (log != null && runs > 0) {
            log.record(new AuditLog.BusinessAction("ARCHIVE", "pay", "result_archive", null, null,
                    java.util.Map.of("beforeMonth", before.toString(), "runs", String.valueOf(runs),
                            "employees", String.valueOf(employees))));
        }
        return new ArchiveResult(before, runs, employees);
    }
}
