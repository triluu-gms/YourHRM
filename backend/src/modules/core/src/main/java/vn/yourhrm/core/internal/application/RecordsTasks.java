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
}
