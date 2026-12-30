package vn.yourhrm.saas.internal.application.audit;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;

/**
 * Runs the {@link PlatformAuditSealer} as the platform scheduled task {@code saas.PlatformAuditSeal} (single runner,
 * ADR-0011) every {@code yhrm.audit.sealer.interval} (default 5 s) when {@code yhrm.audit.sealer.url} configures a
 * connection of the role {@code yhrm_audit_sealer} (the same setting as Core's tenant chain sealer).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.audit.sealer.url")
class PlatformAuditSealerScheduling implements ScheduledTask {

    private final PlatformAuditSealer sealer;
    private final JdbcTemplate jdbc;
    private final Duration interval;

    PlatformAuditSealerScheduling(PlatformAuditSealer sealer, @Value("${yhrm.audit.sealer.url}") String url,
            @Value("${yhrm.audit.sealer.username:yhrm_audit_sealer}") String username,
            @Value("${yhrm.audit.sealer.password:}") String password,
            @Value("${yhrm.audit.sealer.interval:5s}") Duration interval) {
        this.sealer = sealer;
        this.jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        this.interval = interval;
    }

    @Override
    public String name() {
        return "saas.PlatformAuditSeal";
    }

    @Override
    public Duration fixedDelay() {
        return interval;
    }

    @Override
    public void run(Run run) {
        sealer.sealPending(jdbc);
    }
}
