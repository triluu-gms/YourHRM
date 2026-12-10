package vn.yourhrm.saas.internal.infra.tenant;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.application.tenant.TenantSettingsService.TenantSettings;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** {@code saas.tenant_settings} of the bound tenant ({@code yhrm_app_saas} under RLS). */
@Repository
public class TenantSettingsStore {

    private final SaasDb db;

    public TenantSettingsStore(SaasDb db) {
        this.db = db;
    }

    public Optional<TenantSettings> get() {
        return db.jdbc().sql("""
                        select default_locale, time_zone, date_format, number_format, currency_code,
                               fiscal_year_start_month, week_start_day, version, updated_at, updated_by
                          from saas.tenant_settings""")
                .query((rs, n) -> {
                    Timestamp ts = rs.getTimestamp(9);
                    return new TenantSettings(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5).strip(), rs.getInt(6), rs.getInt(7), rs.getInt(8),
                            ts == null ? null : ts.toInstant(), rs.getObject(10, UUID.class));
                })
                .optional();
    }

    /** Inserts (version 0 expected, none stored) or updates optimistically; false = the version moved on. */
    public boolean save(TenantSettings s, int expectedVersion, UUID by) {
        int n = db.jdbc().sql("""
                        update saas.tenant_settings
                           set default_locale = :l, time_zone = :tz, date_format = :df, number_format = :nf,
                               currency_code = :cur, fiscal_year_start_month = :fy, week_start_day = :wd,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and version = :v""")
                .param("l", s.defaultLocale()).param("tz", s.timeZone()).param("df", s.dateFormat())
                .param("nf", s.numberFormat()).param("cur", s.currencyCode()).param("fy", s.fiscalYearStartMonth())
                .param("wd", s.weekStartDay()).param("by", by).param("t", TenantContext.current().tenantId())
                .param("v", expectedVersion).update();
        if (n == 1) {
            return true;
        }
        if (expectedVersion != 0 || get().isPresent()) {
            return false;
        }
        return db.jdbc().sql("""
                        insert into saas.tenant_settings (tenant_id, default_locale, time_zone, date_format,
                               number_format, currency_code, fiscal_year_start_month, week_start_day, created_by,
                               updated_by, version)
                        values (:t, :l, :tz, :df, :nf, :cur, :fy, :wd, :by, :by, 1)
                        on conflict (tenant_id) do nothing""")
                .param("t", TenantContext.current().tenantId()).param("l", s.defaultLocale())
                .param("tz", s.timeZone()).param("df", s.dateFormat()).param("nf", s.numberFormat())
                .param("cur", s.currencyCode()).param("fy", s.fiscalYearStartMonth()).param("wd", s.weekStartDay())
                .param("by", by).update() == 1;
    }
}
