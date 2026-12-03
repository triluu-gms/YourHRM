package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.CertificateView;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService.YtdStatement;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.DependantClaim;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore.Certificate;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore.Withholding;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The employee's own PIT pages on ESS (US-PAY-098, BR-PAY-104), all with {@code pay.pit.self} on the employment (SELF
 * scope; anything else is not found): the withholding certificates issued to them (cancelled ones hidden) and the link
 * to the certificate's PDF, the annual income summary (frozen runs and opening balances, plus the finalisation result
 * when the employer finalised for them) and the dependant deductions applied month by month with the registered
 * claims behind them. Read only; tax codes and identity numbers are never returned.
 */
@Service
public class PitSelfService {

    /** The year's income summary: the year-to-date statement and, once approved, the employer's finalisation. */
    public record IncomeSummary(YtdStatement statement, Finalised finalisation) {
    }

    /** The employee's line of the approved (or later) finalisation the employer made for them. */
    public record Finalised(boolean authorised, BigDecimal pitDue, BigDecimal pitWithheld, BigDecimal refund,
            BigDecimal payable, String adjustmentStatus) {
    }

    /** One month: the dependants counted and the family deduction applied by the frozen runs of the month. */
    public record DeductionMonth(LocalDate taxMonth, boolean familyApplied, int dependants,
            BigDecimal selfDeduction, BigDecimal dependantDeduction) {
    }

    /** A registered dependant claim (People) overlapping the year; {@code toMonth} null = open. */
    public record Claim(UUID dependantId, String relationshipCode, LocalDate fromMonth, LocalDate toMonth,
            String reasonCode) {
    }

    public record DependantDeductions(UUID employmentId, int taxYear, List<DeductionMonth> months,
            BigDecimal selfDeduction, BigDecimal dependantDeduction, List<Claim> claims) {
    }

    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PitStore pit;
    private final PitFinalisationStore finalisations;
    private final PitCertificateStore certificateStore;
    private final PitCertificateService certificates;
    private final PitLedgerService ledger;

    PitSelfService(ProjectionStore projections, AuthorizationService authz, PitStore pit,
            PitFinalisationStore finalisations, PitCertificateStore certificateStore,
            PitCertificateService certificates, PitLedgerService ledger) {
        this.projections = projections;
        this.authz = authz;
        this.pit = pit;
        this.finalisations = finalisations;
        this.certificateStore = certificateStore;
        this.certificates = certificates;
        this.ledger = ledger;
    }

    /** The certificates issued to the employment, by year and number; cancelled ones are not shown. */
    @PayTransactional(readOnly = true)
    public List<CertificateView> certificates(UUID employmentId) {
        self(employmentId);
        return certificateStore.list(null, null, employmentId, null).stream()
                .filter(c -> !"CANCELLED".equals(c.status())).map(certificates::view).toList();
    }

    /** A short-lived link to the PDF of the employee's own certificate (Core re-checks {@code pay.pit.view}). */
    @PayTransactional(readOnly = true)
    public Documents.DownloadLink certificatePdf(UUID certificateId) {
        Certificate c = certificateStore.find(certificateId, false)
                .filter(x -> x.employmentId() != null && !"CANCELLED".equals(x.status()))
                .orElseThrow(() -> ApiException.notFound("PIT certificate", certificateId));
        try {
            self(c.employmentId());
        } catch (ApiException e) {
            throw ApiException.notFound("PIT certificate", certificateId);
        }
        return certificates.link(c);
    }

    @PayTransactional(readOnly = true)
    public IncomeSummary incomeSummary(UUID employmentId, int taxYear) {
        ProfileRow p = self(employmentId);
        Finalised f = finalisations.settledLine(employmentId, taxYear)
                .map(l -> new Finalised(l.authorised(), l.pitDue(), l.pitWithheld(), l.refund(), l.payable(),
                        l.adjustmentStatus()))
                .orElse(null);
        return new IncomeSummary(ledger.statement(p, taxYear), f);
    }

    @PayTransactional(readOnly = true)
    public DependantDeductions dependantDeductions(UUID employmentId, int taxYear) {
        ProfileRow p = self(employmentId);
        Map<LocalDate, List<Withholding>> byMonth = new LinkedHashMap<>();
        pit.ofPersonYear(p.personId(), taxYear).stream().filter(w -> w.employmentId().equals(employmentId))
                .forEach(w -> byMonth.computeIfAbsent(w.taxMonth(), k -> new ArrayList<>()).add(w));
        List<DeductionMonth> months = new ArrayList<>();
        byMonth.forEach((m, ws) -> {
            Withholding last = ws.getLast();
            months.add(new DeductionMonth(m, ws.stream().anyMatch(Withholding::familyApplied), last.dependants(),
                    ws.stream().map(Withholding::selfDeduction).reduce(BigDecimal.ZERO, BigDecimal::add),
                    ws.stream().map(Withholding::dependantDeduction).reduce(BigDecimal.ZERO, BigDecimal::add)));
        });
        List<Claim> claims = projections.dependantClaims(employmentId, LocalDate.of(taxYear, 1, 1),
                LocalDate.of(taxYear, 12, 1)).stream()
                .map((DependantClaim c) -> new Claim(c.dependantId(), c.relationshipCode(), c.fromMonth(),
                        c.toMonth(), c.reasonCode()))
                .toList();
        return new DependantDeductions(employmentId, taxYear, months,
                months.stream().map(DeductionMonth::selfDeduction).reduce(BigDecimal.ZERO, BigDecimal::add),
                months.stream().map(DeductionMonth::dependantDeduction).reduce(BigDecimal.ZERO, BigDecimal::add),
                claims);
    }

    /** The employment, if the caller holds {@code pay.pit.self} on it (SELF scope); otherwise not found. */
    private ProfileRow self(UUID employmentId) {
        return (employmentId == null ? java.util.Optional.<ProfileRow>empty() : projections.profile(employmentId))
                .filter(p -> authz.can(PayrollPermissions.PIT_SELF, new AuthorizationTarget.Employee(
                        p.employmentId(), p.legalEntityId(), p.orgUnitId(), null)))
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
    }
}
