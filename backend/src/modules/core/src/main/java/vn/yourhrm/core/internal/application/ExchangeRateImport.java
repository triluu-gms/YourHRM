package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.internal.application.ExchangeRateService.RateInput;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Excel import of the tenant's exchange rates (BR-CORE-088): one row per pair, rate type and date; an existing tenant
 * rate of the same key is updated. Partial commit allowed (each row stands alone). Needs
 * {@code core.exchange_rate.update}.
 */
@Component
public class ExchangeRateImport implements ImportType {

    static final String CODE = "CORE_EXCHANGE_RATE";
    static final String ENTITY = "core.exchange_rate";

    private final ExchangeRateService rates;
    private final JdbcClient jdbc;

    public ExchangeRateImport(ExchangeRateService rates, JdbcClient jdbc) {
        this.rates = rates;
        this.jdbc = jdbc;
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "core", "Tỷ giá", "Exchange rates", "1", CorePermissions.EXCHANGE_RATE_UPDATE,
                List.of(Column.of("from_currency", "Từ tiền tệ", "From currency", ColumnType.TEXT, true),
                        Column.of("to_currency", "Sang tiền tệ", "To currency", ColumnType.TEXT, true),
                        Column.of("rate_type", "Loại tỷ giá", "Rate type", ColumnType.TEXT, true),
                        Column.of("rate_date", "Ngày tỷ giá", "Rate date", ColumnType.DATE, true),
                        Column.of("rate", "Tỷ giá", "Rate", ColumnType.DECIMAL, true),
                        Column.of("source", "Nguồn", "Source", ColumnType.TEXT, false),
                        Column.of("note", "Ghi chú", "Note", ColumnType.TEXT, false)),
                List.of("from_currency", "to_currency", "rate_type", "rate_date"), true, false, List.of(), List.of());
    }

    private RateInput input(ImportRow row) {
        return new RateInput(row.text("from_currency"), row.text("to_currency"),
                row.text("rate_type") == null ? null : row.text("rate_type").strip().toUpperCase(java.util.Locale.ROOT),
                row.date("rate_date"), row.decimal("rate"), row.text("source"), row.text("note"));
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        RateInput in = input(row);
        try {
            ExchangeRateService.validate(in);
        } catch (ApiException e) {
            out.add(RowMessage.error(e.code().equals("invalid-rate-type") ? "rate_type" : "rate", e.code(),
                    "Dòng không hợp lệ: " + e.getMessage(), e.getMessage()));
            return out;
        }
        for (String col : List.of("from_currency", "to_currency")) {
            Boolean known = jdbc.sql("select exists (select 1 from core.currency where currency_code = :c)")
                    .param("c", ExchangeRateService.upper(row.text(col))).query(Boolean.class).single();
            if (!Boolean.TRUE.equals(known)) {
                out.add(RowMessage.error(col, "unknown-currency", "Mã tiền tệ không tồn tại", "Unknown currency code"));
            }
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        RateInput in = input(row);
        boolean exists = Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from core.exchange_rate where tenant_id = sys.current_tenant_id()
                   and from_currency = :f and to_currency = :to and rate_type = :rt and rate_date = :d)""")
                .param("f", ExchangeRateService.upper(in.fromCurrency()))
                .param("to", ExchangeRateService.upper(in.toCurrency())).param("rt", in.rateType())
                .param("d", in.rateDate()).query(Boolean.class).single());
        var v = rates.upsert(in);
        return exists ? CommitResult.updated(ENTITY, v.id()) : CommitResult.created(ENTITY, v.id());
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return rows.stream().anyMatch(r -> "UPDATED".equals(r.action()))
                ? List.of("The job updated existing rates; their previous values are not restored automatically")
                : List.of();
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        UUID[] created = rows.stream().filter(r -> "CREATED".equals(r.action())).map(CommittedRow::targetId)
                .toArray(UUID[]::new);
        jdbc.sql("delete from core.exchange_rate where tenant_id = :t and id = any(:ids)")
                .param("t", ctx.tenantId()).param("ids", created).update();
    }
}
