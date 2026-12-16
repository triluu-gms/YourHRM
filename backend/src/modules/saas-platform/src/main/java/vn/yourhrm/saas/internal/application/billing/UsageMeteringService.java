package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.UsageMetricSource;
import vn.yourhrm.saas.api.UsageMetricSource.Measurement;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.saas.internal.infra.usage.UsageStore.UsageRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Automated usage metering (BR-SAAS-013, P4), replacing the P1 manual month-end report: every day, for every live
 * tenant, each {@link UsageMetricSource} measures its metric in the tenant's context and the value lands in
 * {@code saas.usage_record} (one row per metric × module × legal entity × day, re-measuring replaces it, frozen months
 * are left alone). The billable headcount keeps coming from People's month-end snapshot
 * ({@code saas.BillableHeadcount}, BR-SAAS-012). The month summary is what the Tenant Owner and the operator see:
 * gauges (active users, storage GB, billable persons) at their last / peak value, counters (API calls, e-mails, SMS,
 * Zalo, e-signatures) summed.
 */
@Service
public class UsageMeteringService {

    private static final Logger log = LoggerFactory.getLogger(UsageMeteringService.class);

    /** Metrics whose month value is the last (and peak) daily value rather than the sum. */
    public static final Set<String> GAUGES = Set.of("BILLABLE_PERSON", "ACTIVE_ACCOUNTS", "ACTIVE_USER", "STORAGE_GB");
    /** Metrics an add-on price ({@code addon.<metric>}) may bill (D-dev1-06); ACTIVE_ACCOUNTS is reference only. */
    public static final Set<String> BILLABLE_ADDON_METRICS = Set.of("STORAGE_GB", "API_CALL", "EMAIL_SENT", "SMS_SENT",
            "ZNS_SENT", "ESIGN_TXN");
    public static final List<String> METRICS = List.of("BILLABLE_PERSON", "ACTIVE_ACCOUNTS", "STORAGE_GB", "API_CALL",
            "EMAIL_SENT", "SMS_SENT", "ZNS_SENT", "ESIGN_TXN");

    public record MeteringReport(LocalDate day, int tenants, int rows, List<String> errors) {
    }

    /** One metric of the month: {@code total} = last value of a gauge / sum of a counter. */
    public record MetricSummary(String metric, boolean gauge, BigDecimal total, BigDecimal peak, LocalDate lastMeasuredOn,
            Map<String, BigDecimal> byModule, List<DailyValue> daily) {
    }

    public record DailyValue(LocalDate day, BigDecimal quantity) {
    }

    public record UsageSummary(UUID tenantId, LocalDate month, List<MetricSummary> metrics, boolean frozen) {
    }

    private final ObjectProvider<UsageMetricSource> sources;
    private final UsageStore usage;
    private final JsonMapper json;
    private final TransactionTemplate saasTx;
    private final BillingExclusions exclusions;

    public UsageMeteringService(ObjectProvider<UsageMetricSource> sources, UsageStore usage, JsonMapper json,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm, BillingExclusions exclusions) {
        this.exclusions = exclusions;
        this.sources = sources;
        this.usage = usage;
        this.json = json;
        this.saasTx = new TransactionTemplate(saasTm);
    }

    /** Measures {@code day} for every live tenant; one tenant or source failing does not stop the others. */
    public MeteringReport meterDay(LocalDate day) {
        List<UsageMetricSource> all = sources.orderedStream().toList();
        List<String> errors = new ArrayList<>();
        int rows = 0;
        // tenants excluded from billing (sandbox, D-dev2-20) are not metered
        List<UUID> tenants = usage.liveTenants().stream().filter(t -> !exclusions.excluded(t)).toList();
        String ref = "metering:" + day;
        for (UUID tenant : tenants) {
            TenantContext ctx = new TenantContext(tenant, null, null, Ids.newId().toString(), null);
            for (UsageMetricSource source : all) {
                try {
                    rows += TenantContext.callWith(ctx, () -> saasTx.execute(s -> {
                        int n = 0;
                        for (Measurement m : source.measure(day)) {
                            usage.upsertMetric(tenant, day, source.metric(), m.module(), m.legalEntityId(),
                                    m.quantity() == null ? BigDecimal.ZERO : m.quantity(), ref,
                                    json.writeValueAsString(m.detail() == null ? Map.of() : m.detail()));
                            n++;
                        }
                        return n;
                    }));
                } catch (Exception e) {
                    errors.add(tenant + "/" + source.metric() + ": " + e.getMessage());
                    log.warn("Metering {} of tenant {} on {} failed", source.metric(), tenant, day, e);
                }
            }
        }
        log.info("Usage metering of {}: {} tenants, {} rows, {} failures", day, tenants.size(), rows, errors.size());
        return new MeteringReport(day, tenants.size(), rows, List.copyOf(errors));
    }

    /** The bound tenant's month (Tenant Owner, {@code saas.billing.view}). */
    @SaasTransactional(readOnly = true)
    public UsageSummary own(YearMonth month) {
        UUID tenant = TenantContext.current().tenantId();
        return summary(tenant, month, exclusions.excluded(tenant) ? List.of() : usage.ownMonth(month.atDay(1)));
    }

    /** Any tenant's month (operator back-office). */
    @PlatformTransactional(readOnly = true)
    public UsageSummary of(UUID tenantId, YearMonth month) {
        if (tenantId == null) {
            throw ApiException.unprocessable("invalid-tenant", "A tenant is required");
        }
        return summary(tenantId, month, exclusions.excluded(tenantId) ? List.of() : usage.month(tenantId, month.atDay(1)));
    }

    static UsageSummary summary(UUID tenant, YearMonth month, List<UsageRow> rows) {
        List<MetricSummary> out = new ArrayList<>();
        for (String metric : METRICS) {
            List<UsageRow> mine = rows.stream().filter(r -> metric.equals(r.metric())).toList();
            if (mine.isEmpty()) {
                continue;
            }
            boolean gauge = GAUGES.contains(metric);
            TreeMap<LocalDate, BigDecimal> perDay = new TreeMap<>();
            for (UsageRow r : mine) {
                perDay.merge(r.measuredOn(), r.quantity(), BigDecimal::add);
            }
            LocalDate last = perDay.lastKey();
            BigDecimal peak = perDay.values().stream().reduce(BigDecimal.ZERO, BigDecimal::max);
            BigDecimal total = gauge ? perDay.get(last) : perDay.values().stream().reduce(BigDecimal.ZERO,
                    BigDecimal::add);
            Map<String, BigDecimal> byModule = new LinkedHashMap<>();
            for (UsageRow r : mine) {
                if (r.module() != null && (!gauge || r.measuredOn().equals(last))) {
                    byModule.merge(r.module(), r.quantity(), BigDecimal::add);
                }
            }
            List<DailyValue> daily = perDay.entrySet().stream().map(e -> new DailyValue(e.getKey(), plain(e.getValue())))
                    .toList();
            byModule.replaceAll((k, v) -> plain(v));
            out.add(new MetricSummary(metric, gauge, plain(total), plain(peak), last, byModule, daily));
        }
        boolean frozen = !rows.isEmpty() && rows.stream().allMatch(UsageRow::frozen);
        return new UsageSummary(tenant, month.atDay(1), out, frozen);
    }

    static BigDecimal plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
