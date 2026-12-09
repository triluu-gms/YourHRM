package vn.yourhrm.saas.internal.application.tenant;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.tenant.TenantSettingsStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Tenant display defaults (BR-SAAS-025, US-SAAS-006): default language vi/en, time zone (Asia/Ho_Chi_Minh), date and
 * number formats, currency (VND), fiscal-year start month and week start day. Every user reads them; the Tenant Admin
 * changes them (row-audited). A user's own language is Core's {@code user_account.locale}; the logo is Core's company
 * group profile (document service).
 */
@Service
public class TenantSettingsService {

    public record TenantSettings(String defaultLocale, String timeZone, String dateFormat, String numberFormat,
            String currencyCode, Integer fiscalYearStartMonth, Integer weekStartDay, Integer version, Instant updatedAt,
            UUID updatedBy) {
    }

    static final Set<String> LOCALES = Set.of("vi-VN", "en-US");
    static final Set<String> DATE_FORMATS = Set.of("dd/MM/yyyy", "yyyy-MM-dd", "MM/dd/yyyy");
    static final Set<String> NUMBER_FORMATS = Set.of("DOT_COMMA", "COMMA_DOT", "SPACE_COMMA");
    static final Set<String> CURRENCIES = Set.of("VND", "USD");
    static final TenantSettings DEFAULTS = new TenantSettings("vi-VN", "Asia/Ho_Chi_Minh", "dd/MM/yyyy", "DOT_COMMA",
            "VND", 1, 1, 0, null, null);

    private final TenantSettingsStore store;

    public TenantSettingsService(TenantSettingsStore store) {
        this.store = store;
    }

    static void checkZone(String zone) {
        try {
            ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw ApiException.unprocessable("invalid-time-zone", "Unknown time zone " + zone);
        }
    }

    /** The settings of the caller's tenant (defaults when none were stored yet). */
    @SaasTransactional(readOnly = true)
    public TenantSettings get() {
        return store.get().orElse(DEFAULTS);
    }

    @SaasTransactional
    public TenantSettings update(TenantSettings in, int expectedVersion) {
        if (in == null) {
            throw ApiException.unprocessable("invalid-settings", "A body is required");
        }
        TenantSettings current = get();
        TenantSettings next = new TenantSettings(
                pick(in.defaultLocale(), current.defaultLocale(), LOCALES, "defaultLocale"),
                in.timeZone() == null ? current.timeZone() : in.timeZone(),
                pick(in.dateFormat(), current.dateFormat(), DATE_FORMATS, "dateFormat"),
                pick(in.numberFormat(), current.numberFormat(), NUMBER_FORMATS, "numberFormat"),
                pick(in.currencyCode(), current.currencyCode(), CURRENCIES, "currencyCode"),
                in.fiscalYearStartMonth() == null ? current.fiscalYearStartMonth() : in.fiscalYearStartMonth(),
                in.weekStartDay() == null ? current.weekStartDay() : in.weekStartDay(), 0, null, null);
        checkZone(next.timeZone());
        if (next.fiscalYearStartMonth() < 1 || next.fiscalYearStartMonth() > 12) {
            throw ApiException.unprocessable("invalid-settings", "fiscalYearStartMonth is 1..12");
        }
        if (next.weekStartDay() < 1 || next.weekStartDay() > 7) {
            throw ApiException.unprocessable("invalid-settings", "weekStartDay is 1 (Monday) .. 7 (Sunday)");
        }
        if (current.version().intValue() != expectedVersion) {
            throw ApiException.conflict("stale-version",
                    "The settings were changed (version " + current.version() + "); reload and retry");
        }
        if (!store.save(next, expectedVersion, TenantContext.current().userAccountId())) {
            throw ApiException.conflict("stale-version", "The settings were changed; reload and retry");
        }
        return get();
    }

    private static String pick(String value, String current, Set<String> allowed, String field) {
        if (value == null) {
            return current;
        }
        if (!allowed.contains(value)) {
            throw ApiException.unprocessable("invalid-settings", field + " is one of " + allowed);
        }
        return value;
    }
}
