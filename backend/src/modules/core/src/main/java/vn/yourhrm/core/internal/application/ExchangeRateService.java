package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.ExchangeRates;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Exchange-rate table (BR-CORE-088, gap §5 #19): reference rates (sentinel tenant: SBV / bank, loaded by the platform)
 * and the tenant's own rates (manual entry, Excel import {@link ExchangeRateImport}), which shadow a reference rate of
 * the same pair, type and date (R2-11). The as-of lookup ({@link ExchangeRates}, P-26) takes the latest rate date on
 * or before the asked date. Only tenant rows can be changed; every change is row-audited.
 */
@Service
public class ExchangeRateService implements ExchangeRates {

    public static final Set<String> RATE_TYPES = Set.of(SBV_CENTRAL, BANK_BUY, BANK_SELL, BANK_TRANSFER);
    private static final BigDecimal MAX_RATE = new BigDecimal("999999999999");

    public record RateView(UUID id, String fromCurrency, String toCurrency, String rateType, LocalDate rateDate,
            BigDecimal rate, String source, String note, boolean tenantRate, Instant updatedAt) {
    }

    public record RateInput(String fromCurrency, String toCurrency, String rateType, LocalDate rateDate,
            BigDecimal rate, String source, String note) {
    }

    private static final String SELECT = """
            select id, from_currency, to_currency, rate_type, rate_date, rate, source, note,
                   tenant_id <> sys.global_tenant_id() as tenant_rate, updated_at
              from core.exchange_rate
            """;

    private final JdbcClient jdbc;

    public ExchangeRateService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static RateView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RateView(rs.getObject(1, UUID.class), rs.getString(2).strip(), rs.getString(3).strip(),
                rs.getString(4), rs.getObject(5, LocalDate.class), rs.getBigDecimal(6).stripTrailingZeros(),
                rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getObject(10, OffsetDateTime.class).toInstant());
    }

    /** Rates of the tenant and the reference rates, newest first; every filter optional. */
    @Transactional(readOnly = true)
    public List<RateView> list(String from, String to, String rateType, LocalDate dateFrom, LocalDate dateTo,
            Boolean tenantOnly, int limit) {
        if (limit < 1 || limit > 1000) {
            throw ApiException.unprocessable("invalid-limit", "1 <= limit <= 1000");
        }
        return jdbc.sql(SELECT + """
                 where (cast(:f as text) is null or from_currency = :f)
                   and (cast(:to as text) is null or to_currency = :to)
                   and (cast(:rt as text) is null or rate_type = :rt)
                   and (cast(:df as date) is null or rate_date >= :df)
                   and (cast(:dt as date) is null or rate_date <= :dt)
                   and (not coalesce(cast(:own as boolean), false) or tenant_id = sys.current_tenant_id())
                 order by rate_date desc, from_currency, to_currency, rate_type,
                          (tenant_id = sys.global_tenant_id())
                 limit :n""")
                .param("f", upper(from)).param("to", upper(to)).param("rt", rateType).param("df", dateFrom)
                .param("dt", dateTo).param("own", tenantOnly).param("n", limit)
                .query(ExchangeRateService::map).list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Rate> rateAsOf(String fromCurrency, String toCurrency, String rateType, LocalDate date) {
        return jdbc.sql(SELECT + """
                 where from_currency = :f and to_currency = :to and rate_type = :rt and rate_date <= :d
                 order by rate_date desc, (tenant_id = sys.global_tenant_id())
                 limit 1""")
                .param("f", upper(fromCurrency)).param("to", upper(toCurrency)).param("rt", rateType).param("d", date)
                .query(ExchangeRateService::map).optional()
                .map(v -> new Rate(v.fromCurrency(), v.toCurrency(), v.rateType(), v.rateDate(), v.rate(), v.source(),
                        v.tenantRate()));
    }

    /** The as-of lookup for the API: 404 {@code no-rate} when none; 422 when older than {@code maxAgeDays}. */
    @Transactional(readOnly = true)
    public Rate requireAsOf(String from, String to, String rateType, LocalDate date, Integer maxAgeDays) {
        String type = rateType == null ? SBV_CENTRAL : rateType;
        validateType(type);
        Rate r = rateAsOf(from, to, type, date).orElseThrow(() -> new ApiException(
                org.springframework.http.HttpStatus.NOT_FOUND, "no-rate",
                "No " + type + " rate " + upper(from) + "/" + upper(to) + " on or before " + date));
        if (maxAgeDays != null && r.rateDate().isBefore(date.minusDays(maxAgeDays))) {
            throw ApiException.unprocessable("stale-rate", "The latest rate is of " + r.rateDate()
                    + ", older than " + maxAgeDays + " days");
        }
        return r;
    }

    @Transactional
    public RateView create(RateInput in) {
        validate(in);
        TenantContext ctx = TenantContext.current();
        UUID id = Ids.newId();
        try {
            jdbc.sql("""
                    insert into core.exchange_rate (tenant_id, id, from_currency, to_currency, rate_type, rate_date, rate,
                           source, note, created_by, updated_by)
                    values (:t, :id, :f, :to, :rt, :d, :r, :src, :note, :by, :by)""")
                    .param("t", ctx.tenantId()).param("id", id).param("f", upper(in.fromCurrency()))
                    .param("to", upper(in.toCurrency())).param("rt", in.rateType()).param("d", in.rateDate())
                    .param("r", in.rate()).param("src", source(in.source())).param("note", in.note())
                    .param("by", ctx.userAccountId())
                    .update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-rate", "The tenant already has a " + in.rateType() + " rate "
                    + upper(in.fromCurrency()) + "/" + upper(in.toCurrency()) + " of " + in.rateDate());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("unknown-currency", "Unknown currency code");
        }
        return get(id);
    }

    /** Creates the tenant rate of the pair / type / date, or updates the existing one (import upsert). */
    @Transactional
    public RateView upsert(RateInput in) {
        validate(in);
        Optional<UUID> existing = jdbc.sql("""
                select id from core.exchange_rate where tenant_id = sys.current_tenant_id() and from_currency = :f
                   and to_currency = :to and rate_type = :rt and rate_date = :d""")
                .param("f", upper(in.fromCurrency())).param("to", upper(in.toCurrency())).param("rt", in.rateType())
                .param("d", in.rateDate()).query(UUID.class).optional();
        return existing.map(id -> update(id, in.rate(), in.source(), in.note())).orElseGet(() -> create(in));
    }

    @Transactional
    public RateView update(UUID id, BigDecimal rate, String source, String note) {
        requireTenantRow(id);
        validateRate(rate);
        jdbc.sql("""
                update core.exchange_rate set rate = :r, source = :src, note = :note, updated_at = now(), updated_by = :by
                 where tenant_id = sys.current_tenant_id() and id = :id""")
                .param("r", rate).param("src", source(source)).param("note", note)
                .param("by", TenantContext.current().userAccountId()).param("id", id).update();
        return get(id);
    }

    @Transactional
    public void delete(UUID id) {
        requireTenantRow(id);
        jdbc.sql("delete from core.exchange_rate where tenant_id = sys.current_tenant_id() and id = :id")
                .param("id", id).update();
    }

    @Transactional(readOnly = true)
    public RateView get(UUID id) {
        return jdbc.sql(SELECT + " where id = :id").param("id", id).query(ExchangeRateService::map).optional()
                .orElseThrow(() -> ApiException.notFound("Exchange rate", id));
    }

    private void requireTenantRow(UUID id) {
        RateView v = get(id);
        if (!v.tenantRate()) {
            throw ApiException.conflict("reference-rate", "Reference rates are maintained by the platform");
        }
    }

    static void validate(RateInput in) {
        if (in.fromCurrency() == null || in.toCurrency() == null || in.rateDate() == null) {
            throw ApiException.unprocessable("missing-field", "fromCurrency, toCurrency and rateDate are required");
        }
        if (upper(in.fromCurrency()).equals(upper(in.toCurrency()))) {
            throw ApiException.unprocessable("same-currency", "The two currencies must differ");
        }
        validateType(in.rateType());
        validateRate(in.rate());
    }

    static void validateType(String rateType) {
        if (rateType == null || !RATE_TYPES.contains(rateType)) {
            throw ApiException.unprocessable("invalid-rate-type", "Rate type is one of " + RATE_TYPES);
        }
    }

    static void validateRate(BigDecimal rate) {
        if (rate == null || rate.signum() <= 0 || rate.compareTo(MAX_RATE) > 0 || rate.scale() > 8) {
            throw ApiException.unprocessable("invalid-rate", "The rate must be positive with at most 8 decimals");
        }
    }

    private static String source(String s) {
        return s == null || s.isBlank() ? "MANUAL" : s.strip();
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }
}
