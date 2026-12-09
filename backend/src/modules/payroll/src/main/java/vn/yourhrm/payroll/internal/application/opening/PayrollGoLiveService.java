package vn.yourhrm.payroll.internal.application.opening;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.opening.LegacyPayrollStore;
import vn.yourhrm.shared.common.onboarding.PayrollComparisonSource;

/**
 * Payroll's side of the pre-go-live payroll comparison (BR-SAAS-073, US-SAAS-069/070) for SaaS's variance report: the
 * imported legacy final payroll and the results of a COMPARISON run (component lines and {@code TOTAL.*}). System
 * call in the current tenant; SaaS checks {@code saas.golive.view} and the legal entity first.
 */
@Service
class PayrollGoLiveService implements PayrollComparisonSource {

    private final LegacyPayrollStore store;

    PayrollGoLiveService(LegacyPayrollStore store) {
        this.store = store;
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<ComparisonRun> run(UUID runId) {
        return store.run(runId);
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<Amount> results(UUID runId) {
        return store.results(runId);
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<Amount> legacy(UUID legalEntityId, LocalDate periodMonth) {
        return store.legacy(legalEntityId, periodMonth.withDayOfMonth(1));
    }
}
