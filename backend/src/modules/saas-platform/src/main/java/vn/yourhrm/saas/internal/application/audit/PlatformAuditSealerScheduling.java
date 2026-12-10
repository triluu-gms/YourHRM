package vn.yourhrm.saas.internal.application.audit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the {@link PlatformAuditSealer} every {@code yhrm.audit.sealer.interval} (default 5 s) when
 * {@code yhrm.audit.sealer.url} configures a connection of the role {@code yhrm_audit_sealer} (the same setting as
 * Core's tenant chain sealer; concurrent sealers are safe, the chain head is locked).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.audit.sealer.url")
class PlatformAuditSealerScheduling {

    private final PlatformAuditSealer sealer;
    private final JdbcTemplate jdbc;

    PlatformAuditSealerScheduling(PlatformAuditSealer sealer, @Value("${yhrm.audit.sealer.url}") String url,
            @Value("${yhrm.audit.sealer.username:yhrm_audit_sealer}") String username,
            @Value("${yhrm.audit.sealer.password:}") String password) {
        this.sealer = sealer;
        this.jdbc = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
    }

    @Scheduled(fixedDelayString = "${yhrm.audit.sealer.interval:5s}")
    void seal() {
        sealer.sealPending(jdbc);
    }
}
