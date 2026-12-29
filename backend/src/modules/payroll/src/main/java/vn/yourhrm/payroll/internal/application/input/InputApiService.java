package vn.yourhrm.payroll.internal.application.input;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.BatchView;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.InputView;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.RowInput;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.input.InputApiStore;
import vn.yourhrm.payroll.internal.infra.input.InputApiStore.RequestRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Variable inputs pushed by SaaS API clients (BR-PAY-029, Phase 2 part): a batch of rows for a pay period, validated
 * exactly like a manual batch (all or nothing, 422 names the first bad row) and stored as an input batch of source
 * {@code API}. Idempotent by the client's {@code batchId}: the same key with the same content answers the first batch
 * again ({@code replayed = true}), with other content 409 {@code batch-id-reused}. The batch is versioned and can be
 * rolled back by its key until an approved run consumed it, like any batch. Needs {@code pay.input.api} on the pay
 * group's legal entity.
 */
@Service
public class InputApiService {

    public record Receipt(String batchId, UUID inputBatchId, UUID payPeriodId, String status, int rowCount,
            boolean replayed, int version, List<InputView> rows) {
    }

    private final VariableInputService inputs;
    private final InputApiStore store;

    InputApiService(VariableInputService inputs, InputApiStore store) {
        this.inputs = inputs;
        this.store = store;
    }

    @PayTransactional
    public Receipt push(UUID periodId, String batchId, List<RowInput> rows) {
        String key = key(batchId);
        if (rows == null || rows.isEmpty()) {
            throw ApiException.unprocessable("rows-required", "At least one row is required");
        }
        List<RowInput> normalised = rows.stream().map(r -> r == null ? null : new RowInput(r.employmentId(),
                r.employeeNo(), r.componentCode(), r.qty(), r.rate(), r.amount(), r.effectiveDate(),
                r.targetRunType(), r.sourceType() == null ? "API" : r.sourceType())).toList();
        String sha = sha256(periodId, normalised);
        if (!store.claim(key, periodId, sha, rows.size())) {
            RequestRow known = store.byKey(key).orElseThrow();
            if (!known.requestSha256().equals(sha) || !known.payPeriodId().equals(periodId)) {
                throw ApiException.conflict("batch-id-reused", "Batch " + key + " was already sent with other"
                        + " content; use a new batchId");
            }
            return receipt(key, load(known), true);
        }
        BatchView b = inputs.enter(periodId, normalised, "API", PayrollPermissions.INPUT_API);
        store.attach(key, b.id());
        return receipt(key, b, false);
    }

    @PayTransactional
    public Receipt status(String batchId) {
        String key = key(batchId);
        RequestRow known = store.byKey(key).orElseThrow(() -> ApiException.notFound("input batch", key));
        return receipt(key, load(known), false);
    }

    /** Rolls the batch back; a batch already rolled back is answered as it is (idempotent). */
    @PayTransactional
    public Receipt rollBack(String batchId) {
        String key = key(batchId);
        RequestRow known = store.byKey(key).orElseThrow(() -> ApiException.notFound("input batch", key));
        BatchView b = load(known);
        if ("ROLLED_BACK".equals(b.status())) {
            return receipt(key, b, true);
        }
        return receipt(key, inputs.rollBack(b.id(), b.version(), PayrollPermissions.INPUT_API), false);
    }

    private BatchView load(RequestRow known) {
        if (known.inputBatchId() == null) {
            throw ApiException.notFound("input batch", known.clientKey());
        }
        return inputs.batch(known.inputBatchId(), PayrollPermissions.INPUT_API)
                .orElseThrow(() -> ApiException.notFound("input batch", known.clientKey()));
    }

    private static Receipt receipt(String key, BatchView b, boolean replayed) {
        return new Receipt(key, b.id(), b.payPeriodId(), b.status(), b.rowCount(), replayed, b.version(), b.rows());
    }

    private static String key(String batchId) {
        String k = batchId == null ? "" : batchId.strip();
        if (k.isEmpty() || k.length() > 128) {
            throw ApiException.unprocessable("batch-id-required", "A batchId of 1 to 128 characters is required"
                    + " (the idempotency key)");
        }
        return k;
    }

    /** SHA-256 of the canonical content: the period and each row's fields in order (amounts without trailing 0s). */
    static String sha256(UUID periodId, List<RowInput> rows) {
        StringBuilder sb = new StringBuilder(periodId.toString());
        for (RowInput r : rows) {
            sb.append('\n');
            if (r == null) {
                sb.append("null");
                continue;
            }
            sb.append(Objects.toString(r.employmentId(), "")).append('|')
                    .append(Objects.toString(r.employeeNo(), "")).append('|')
                    .append(r.componentCode() == null ? "" : r.componentCode().strip().toUpperCase(Locale.ROOT))
                    .append('|').append(num(r.qty())).append('|').append(num(r.rate())).append('|')
                    .append(num(r.amount())).append('|').append(Objects.toString(r.effectiveDate(), "")).append('|')
                    .append(Objects.toString(r.targetRunType(), "")).append('|')
                    .append(Objects.toString(r.sourceType(), ""));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String num(BigDecimal v) {
        return v == null ? "" : v.stripTrailingZeros().toPlainString();
    }
}
