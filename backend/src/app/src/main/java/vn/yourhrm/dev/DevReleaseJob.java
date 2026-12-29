package vn.yourhrm.dev;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.internal.application.PermissionCatalogueRegistrar;
import vn.yourhrm.core.internal.application.ProcessTypeRegistrar;
import vn.yourhrm.core.internal.application.SettingRegistrar;

/**
 * LOCAL DEVELOPMENT ONLY ({@code dev} profile): stand-in for the release job (US-TECH-024), as {@code TestReleaseJob}
 * does in the integration tests. Before Core's registrars verify the global catalogues at start-up, it upserts every
 * code-declared permission, process type and setting definition, connected as {@code yhrm_platform} (the role the real
 * release job uses; the runtime roles keep SELECT only). A freshly reset dev database therefore needs no manual
 * catalogue step when a module adds permissions.
 *
 * <p>It also ships the always-on baseline capabilities (R2-18, {@code saas.baseline_capability}) and gives the dev
 * tenant a subscription to every module (plan {@code DEV_ALL}) when it has none, since the sellable modules' endpoints
 * are gated by {@code @Entitled} (BR-SAAS-008): without it People, T&amp;A and Payroll would answer 403.
 */
@Component
@Profile("dev")
public class DevReleaseJob {

    private static final Logger log = LoggerFactory.getLogger(DevReleaseJob.class);

    private final PermissionCatalogueRegistrar permissions;
    private final ProcessTypeRegistrar processTypes;
    private final SettingRegistrar settings;
    private final String url;
    private final String username;
    private final String password;
    private final UUID devTenantId;

    public DevReleaseJob(PermissionCatalogueRegistrar permissions, ProcessTypeRegistrar processTypes,
            SettingRegistrar settings, @Value("${spring.datasource.url}") String url,
            @Value("${yhrm.dev.release-job.username:yhrm_platform}") String username,
            @Value("${yhrm.dev.release-job.password:yhrm_dev}") String password,
            @Value("${yhrm.dev.tenant-id:01900000-0000-7000-8000-000000000001}") UUID devTenantId) {
        this.devTenantId = devTenantId;
        this.permissions = permissions;
        this.processTypes = processTypes;
        this.settings = settings;
        this.url = url;
        this.username = username;
        this.password = password;
    }

    @Order(Ordered.HIGHEST_PRECEDENCE)
    @EventListener(ApplicationReadyEvent.class)
    public void run() {
        try {
            JdbcTemplate platform = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
            platform.execute(PermissionCatalogueRegistrar.renderUpsertSql(permissions.declared()));
            processTypes.declared().values().forEach(d -> platform.execute(processTypes.upsertSqlLiteral(d)));
            NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(platform);
            settings.declared().forEach(d -> named.update(SettingRegistrar.UPSERT, settings.params(d)));
            log.info("DEV release job: {} permissions, {} process types, {} settings upserted as {}",
                    permissions.declared().size(), processTypes.declared().size(), settings.declared().size(), username);
        } catch (RuntimeException e) {
            log.warn("DEV release job failed ({}); catalogues are only verified", e.getMessage());
        }
        try {
            // T&A platform default attendance codes (sentinel tenant rows, BR-ATT-033)
            new JdbcTemplate(new DriverManagerDataSource(url, username, password)).execute(
                    vn.yourhrm.attendance.internal.application.timesheet.TimesheetCatalogues.defaultCodesUpsertSql());
        } catch (RuntimeException e) {
            log.warn("DEV release job: T&A default attendance codes not written ({}); the platform role needs"
                    + " write access to att.attendance_code platform rows", e.getMessage());
        }
        try {
            new JdbcTemplate(new DriverManagerDataSource(url, username, password))
                    .execute(entitlementSeedSql(devTenantId));
            log.info("DEV release job: baseline capabilities and the DEV_ALL subscription of tenant {} in place",
                    devTenantId);
        } catch (RuntimeException e) {
            log.warn("DEV release job: baseline / dev subscription not written ({}); module endpoints may answer"
                    + " 403 feature-not-entitled", e.getMessage());
        }
    }

    /** Row audit on saas.subscription lets the platform role write only operator-attributed rows. */
    static final UUID DEV_OPERATOR_ID = UUID.fromString("01900000-0000-7000-8000-0000000000de");

    /** The baseline capabilities (R2-18) and, when the tenant has no subscription, one to every module. */
    public static String entitlementSeedSql(UUID tenantId) {
        return """
                select set_config('app.operator_id', '%2$s', false);
                insert into saas.baseline_capability (feature_key, owner_module, description, valid_from)
                values ('baseline.core', 'core', 'Core (every P1 Core capability)', date '2020-01-01'),
                       ('baseline.people.master', 'hr', 'People master data', date '2020-01-01'),
                       ('baseline.legal_params', 'saas', 'Legal parameters incl. the national holiday template',
                        date '2020-01-01'),
                       ('baseline.pay.scales_bands', 'pay', 'Pay scales and bands, pay component catalogue',
                        date '2020-01-01'),
                       ('baseline.pay.cost_estimate', 'pay', 'Pay cost estimate (IF-PAY-P-15)', date '2020-01-01'),
                       ('baseline.att.excel_import', 'att', 'Attendance Excel import', date '2020-01-01')
                on conflict do nothing;
                insert into saas.plan (code, name_vi, name_en)
                values ('DEV_ALL', 'Gói dev (mọi module)', 'Dev plan (every module)')
                on conflict (code) do nothing;
                insert into saas.plan_version (plan_id, plan_version, modules, valid_from)
                select id, 1, '["core","hr","att","pay","rec"]', date '2020-01-01' from saas.plan where code = 'DEV_ALL'
                on conflict do nothing;
                insert into saas.subscription (tenant_id, plan_version_id, billing_cycle, start_date, status)
                select '%1$s', pv.id, 'MONTHLY', date '2020-01-01', 'ACTIVE'
                  from saas.plan_version pv join saas.plan p on p.id = pv.plan_id
                 where p.code = 'DEV_ALL' and pv.plan_version = 1
                   and not exists (select 1 from saas.subscription s where s.tenant_id = '%1$s');
                """.formatted(tenantId, DEV_OPERATOR_ID);
    }
}
