package vn.yourhrm.payroll.internal.infra.input;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.input_api_request} (BR-PAY-029 P2, idempotent API batches), inside the caller's transaction. */
@Component
public class InputApiStore {

    public record RequestRow(UUID id, String clientKey, UUID payPeriodId, String requestSha256, UUID inputBatchId,
            int rowCount) {
    }

    private static final String COLUMNS = """
            select id, client_key, pay_period_id, request_sha256, input_batch_id, row_count from pay.input_api_request
            """;

    private final PayDb db;

    public InputApiStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /**
     * Claims {@code clientKey}: true when this call inserted the row, false when the key is already taken (a
     * concurrent claim waits for the other transaction, so the row is then visible).
     */
    public boolean claim(String clientKey, UUID payPeriodId, String sha256, int rows) {
        return db.jdbc().sql("""
                        insert into pay.input_api_request (tenant_id, client_key, pay_period_id, request_sha256,
                                                           row_count, created_by)
                        values (:t, :k, :p, :h, :n, :u)
                        on conflict (tenant_id, client_key) do nothing""")
                .param("t", tenant()).param("k", clientKey).param("p", payPeriodId).param("h", sha256)
                .param("n", rows).param("u", TenantContext.current().userAccountId()).update() == 1;
    }

    public void attach(String clientKey, UUID inputBatchId) {
        db.jdbc().sql("""
                        update pay.input_api_request set input_batch_id = :b
                         where tenant_id = :t and client_key = :k""")
                .param("t", tenant()).param("k", clientKey).param("b", inputBatchId).update();
    }

    public Optional<RequestRow> byKey(String clientKey) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and client_key = :k")
                .param("t", tenant()).param("k", clientKey)
                .query((rs, n) -> new RequestRow(rs.getObject("id", UUID.class), rs.getString("client_key"),
                        rs.getObject("pay_period_id", UUID.class), rs.getString("request_sha256"),
                        rs.getObject("input_batch_id", UUID.class), rs.getInt("row_count")))
                .optional();
    }
}
