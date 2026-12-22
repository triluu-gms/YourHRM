package vn.yourhrm.core.internal.application;

import java.time.Duration;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's audit work as platform scheduled tasks on the SaaS job scheduler (ADR-0011; replaces the former
 * {@code AuditSealerScheduling}, which ran {@code @Scheduled} on every instance that enabled it). The scheduler gives a
 * single runner per task across instances. Active when {@code yhrm.audit.sealer.url} configures a connection of the
 * role {@code yhrm_audit_sealer}, the only role allowed to write the seal columns, chain head and anchors:
 * <ul>
 *   <li>{@code core.AuditSeal}: seals pending events every {@code yhrm.audit.sealer.interval} (default 5 s);</li>
 *   <li>{@code core.AuditDaily} ({@code yhrm.audit.daily-cron}, default 00:05 VN): seals, anchors yesterday, exports
 *       pending anchors to WORM storage and creates the audit partitions ahead (BR-CORE-092);</li>
 *   <li>{@code core.AuditChainVerify} ({@code yhrm.audit.verify-cron}, default 02:30 VN): verification report of every
 *       tenant (US-CORE-092);</li>
 *   <li>{@code core.AuditRetentionPurge} ({@code yhrm.audit.retention-cron}, default 03:30 VN on the 1st):
 *       partitions past retention (BR-CORE-094).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.audit.sealer.url")
class AuditTasks {

    private static final Logger log = LoggerFactory.getLogger(AuditTasks.class);

    /** A task defined by name, schedule and body. */
    record CoreTask(String name, String cron, Duration fixedDelay, Consumer<Run> body) implements ScheduledTask {

        @Override
        public void run(Run run) {
            body.accept(run);
        }
    }

    private final JdbcTemplate sealerDb;

    AuditTasks(@Value("${yhrm.audit.sealer.url}") String url,
            @Value("${yhrm.audit.sealer.username:yhrm_audit_sealer}") String username,
            @Value("${yhrm.audit.sealer.password:}") String password) {
        this.sealerDb = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
    }

    @Bean
    ScheduledTask auditSealTask(AuditSealer sealer, @Value("${yhrm.audit.sealer.interval:5s}") Duration interval) {
        return new CoreTask("core.AuditSeal", null, interval, run -> sealer.sealPending(sealerDb));
    }

    @Bean
    ScheduledTask auditDailyTask(AuditSealer sealer, AuditAnchorExporter exporter, BusinessClock clock,
            @Value("${yhrm.audit.daily-cron:0 5 0 * * *}") String cron,
            @Value("${yhrm.audit.partitions-ahead:3}") int monthsAhead) {
        return new CoreTask("core.AuditDaily", cron, null, run -> {
            Integer created = sealerDb.queryForObject("select audit.maintain_partitions(?)", Integer.class, monthsAhead);
            sealer.sealPending(sealerDb);
            int anchors = sealer.anchor(sealerDb, clock.today().minusDays(1));
            int exported = exporter.exportPending(sealerDb).size();
            log.info("Audit daily: {} partitions created, {} anchors, {} exported to WORM", created, anchors, exported);
        });
    }

    @Bean
    ScheduledTask auditChainVerifyTask(AuditChainVerifier verifier, BusinessClock clock,
            @Value("${yhrm.audit.verify-cron:0 30 2 * * *}") String cron) {
        return new CoreTask("core.AuditChainVerify", cron, null, run -> {
            var reports = verifier.verifyAll(sealerDb, clock.today());
            log.info("Audit chain verification: {} tenants, {} not intact", reports.size(),
                    reports.stream().filter(r -> !r.intact()).count());
        });
    }

    @Bean
    ScheduledTask auditRetentionTask(AuditRetentionService retention,
            @Value("${yhrm.audit.retention-cron:0 30 3 1 * *}") String cron) {
        return new CoreTask("core.AuditRetentionPurge", cron, null, run -> retention.purgeExpired(sealerDb)
                .forEach(d -> log.info("Audit retention: partition {} {} {}", d.partition(), d.outcome(),
                        d.reason() == null ? "" : d.reason())));
    }
}
