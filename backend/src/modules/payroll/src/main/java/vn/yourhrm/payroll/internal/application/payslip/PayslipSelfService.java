package vn.yourhrm.payroll.internal.application.payslip;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.payslip.PayslipService.PayslipView;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The employee's own payslips on ESS (US-PAY-094, BR-PAY-101/104), with {@code pay.payslip.self} on the employment
 * (SELF scope; anything else is not found): the history of published payslips (newest first; a payslip replaced after
 * an unlock stays in the history as SUPERSEDED), one payslip's content (the first view is recorded) and the link to its
 * PDF. Pending (not yet published) and withdrawn payslips are never shown.
 */
@Service
public class PayslipSelfService {

    static final List<String> VISIBLE = List.of("PUBLISHED", "SUPERSEDED");

    private final PayslipStore store;
    private final PayslipService payslips;
    private final ProjectionStore projections;
    private final AuthorizationService authz;

    PayslipSelfService(PayslipStore store, PayslipService payslips, ProjectionStore projections,
            AuthorizationService authz) {
        this.store = store;
        this.payslips = payslips;
        this.projections = projections;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public List<PayslipView> list(UUID employmentId) {
        self(employmentId);
        return store.ofEmployment(employmentId, VISIBLE).stream().map(p -> payslips.view(p, false)).toList();
    }

    @PayTransactional
    public PayslipView get(UUID id) {
        Payslip p = visible(id);
        if (p.firstViewedAt() == null) {
            store.firstViewed(p.id());
        }
        return payslips.view(store.find(p.id(), false).orElseThrow(), true);
    }

    /** A short-lived link to the PDF (Core re-checks {@code pay.payslip.view} on the employee: SELF grant). */
    @PayTransactional(readOnly = true)
    public Documents.DownloadLink pdf(UUID id) {
        return payslips.link(visible(id));
    }

    Payslip visible(UUID id) {
        Payslip p = store.find(id, false).filter(x -> VISIBLE.contains(x.status()))
                .orElseThrow(() -> ApiException.notFound("payslip", id));
        try {
            self(p.employmentId());
        } catch (ApiException e) {
            throw ApiException.notFound("payslip", id);
        }
        return p;
    }

    /** The employment, if the caller holds {@code pay.payslip.self} on it (SELF scope); otherwise not found. */
    ProfileRow self(UUID employmentId) {
        return (employmentId == null ? java.util.Optional.<ProfileRow>empty() : projections.profile(employmentId))
                .filter(p -> authz.can(PayrollPermissions.PAYSLIP_SELF, new AuthorizationTarget.Employee(
                        p.employmentId(), p.legalEntityId(), p.orgUnitId(), null)))
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
    }
}
