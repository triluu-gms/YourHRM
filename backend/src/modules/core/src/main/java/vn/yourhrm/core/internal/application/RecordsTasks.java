package vn.yourhrm.core.internal.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.core.internal.application.AuditTasks.CoreTask;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;

/**
 * Core's records-management tasks on the SaaS scheduler (Dev4 core-p2), always registered (the scheduler itself can
 * be switched off):
 * <ul>
 *   <li>{@code core.MasterDataReleaseNotices} ({@code yhrm.master-data.notice-cron}, default 01:15 VN): announces the
 *       releases of the last {@code yhrm.master-data.notice-catch-up-days} (30) days to tenants that missed them
 *       (BR-CORE-087).</li>
 *   <li>{@code core.ESignPoll} (every {@code yhrm.esign.poll-interval}, default 10 min): open e-signature requests
 *       refreshed from the provider (BR-CORE-103);</li>
 *   <li>{@code core.DocumentRetention} ({@code yhrm.documents.retention-cron}, default 03:45 VN): due dates, archive,
 *       purge of documents past retention and not on legal hold (BR-CORE-104).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class RecordsTasks {

    private static final Logger log = LoggerFactory.getLogger(RecordsTasks.class);

    @Bean
    ScheduledTask masterDataReleaseNoticeTask(MasterDataReleaseNoticeService notices,
            @Value("${yhrm.master-data.notice-cron:0 15 1 * * *}") String cron,
            @Value("${yhrm.master-data.notice-catch-up-days:30}") int days) {
        return new CoreTask("core.MasterDataReleaseNotices", cron, null, run -> {
            int n = notices.catchUp(days);
            if (n > 0) {
                log.info("Master-data release notices caught up: {}", n);
            }
        });
    }

    @Bean
    ScheduledTask esignPollTask(ESignService esign,
            @Value("${yhrm.esign.poll-interval:10m}") java.time.Duration interval) {
        return new CoreTask("core.ESignPoll", null, interval, run -> {
            int n = esign.pollAll();
            if (n > 0) {
                log.info("E-signature requests finished: {}", n);
            }
        });
    }

    @Bean
    ScheduledTask documentRetentionTask(DocumentRetentionService retention,
            @Value("${yhrm.documents.retention-cron:0 45 3 * * *}") String cron) {
        return new CoreTask("core.DocumentRetention", cron, null, run -> {
            var results = retention.runAllTenants();
            log.info("Document retention: {} tenants, {} purged", results.size(),
                    results.values().stream().mapToInt(DocumentRetentionService.RunResult::purged).sum());
        });
    }
}
