package vn.yourhrm.saas.api;

/**
 * Thrown by the framework's row sink to stop a {@link ReportProvider} run: the preview has enough rows, or an export
 * passed the synchronous row limit (BR-SAAS-053 asynchronous exports are Phase 2). Providers let it propagate.
 */
public final class ReportLimitReached extends RuntimeException {

    private final int limit;

    public ReportLimitReached(int limit) {
        super("Row limit " + limit + " reached", null, false, false);
        this.limit = limit;
    }

    public int limit() {
        return limit;
    }
}
