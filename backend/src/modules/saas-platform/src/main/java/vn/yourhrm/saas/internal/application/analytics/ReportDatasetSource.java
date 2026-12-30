package vn.yourhrm.saas.internal.application.analytics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.reporting.ReportService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link DatasetSource} over the report catalogue (D-dev4-12 (b)) with the load guards of the decision: at most
 * {@code yhrm.saas.analytics.max-concurrent-per-tenant} reads of a tenant at a time on this instance (else 429
 * {@code analytics-busy}), at most {@code max-rows} rows held in memory (then {@code truncated}), and a time budget
 * per read ({@code time-budget}, else 422 {@code dataset-timeout}). The SQL statement timeout itself belongs to the
 * module transaction of each {@code ReportProvider}.
 */
@Component
class ReportDatasetSource implements DatasetSource {

    private final ReportService reports;
    private final int maxRows;
    private final Duration budget;
    private final int perTenant;
    private final Map<UUID, Semaphore> running = new ConcurrentHashMap<>();

    ReportDatasetSource(ReportService reports, @Value("${yhrm.saas.analytics.max-rows:20000}") int maxRows,
            @Value("${yhrm.saas.analytics.time-budget:20s}") Duration budget,
            @Value("${yhrm.saas.analytics.max-concurrent-per-tenant:2}") int perTenant) {
        this.reports = reports;
        this.maxRows = maxRows;
        this.budget = budget;
        this.perTenant = perTenant;
    }

    @Override
    public Dataset read(String code, Map<String, Object> parameters) {
        Semaphore s = running.computeIfAbsent(TenantContext.current().tenantId(), t -> new Semaphore(perTenant));
        if (!s.tryAcquire()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "analytics-busy",
                    "Too many analytics reads of the company are running; try again shortly");
        }
        try {
            List<List<Object>> rows = new ArrayList<>();
            ReportService.DatasetRead r = reports.dataset(code, parameters == null ? Map.of() : parameters, maxRows,
                    budget, rows::add);
            return new Dataset(code, r.columns(), rows, r.maskLevel(), r.truncated());
        } catch (ReportService.DatasetTimeout e) {
            throw ApiException.unprocessable("dataset-timeout", "The dataset took too long; narrow the parameters");
        } finally {
            s.release();
        }
    }
}
