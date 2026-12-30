package vn.yourhrm.attendance.internal.application.capture;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.attendance.internal.infra.jobs.AttendanceJobStore;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Background work of online time capture, on the same switch as T&amp;A's nightly job
 * ({@code yhrm.attendance.jobs.enabled}): every 30 s the days that received online punches are recomputed
 * ({@link CaptureRecomputeQueue}, NFR-ATT-002 latency), and every night at 02:15 the GPS position, IP and selfie of
 * check-ins past their retention are purged (NFR-ATT-008). The purge is a privacy obligation, so it also runs for
 * suspended tenants. Tests call {@link CaptureRecomputeQueue#drain()} and {@link CheckInService#purgeExpired}.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.attendance.jobs.enabled", havingValue = "true")
class CaptureScheduling {

    private static final Logger log = LoggerFactory.getLogger(CaptureScheduling.class);

    private final CaptureRecomputeQueue recompute;
    private final CheckInService checkIns;
    private final AttendanceJobStore tenants;
    private final BusinessClock clock;

    CaptureScheduling(CaptureRecomputeQueue recompute, CheckInService checkIns, AttendanceJobStore tenants,
            BusinessClock clock) {
        this.recompute = recompute;
        this.checkIns = checkIns;
        this.tenants = tenants;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${yhrm.attendance.capture.recompute-delay-ms:30000}")
    void recompute() {
        try {
            recompute.drain();
        } catch (RuntimeException e) {
            log.error("Recalculation of online punches failed: {}", e.toString());
        }
    }

    @Scheduled(cron = "${yhrm.attendance.capture.purge-cron:0 15 2 * * *}", zone = "Asia/Ho_Chi_Minh")
    void purge() {
        for (UUID tenant : tenants.tenants()) {
            try {
                TenantContext.runWith(new TenantContext(tenant, null, "att-capture-purge", null, null), () -> {
                    int[] n = checkIns.purgeExpired(clock.today());
                    if (n[0] + n[1] > 0) {
                        log.info("Check-in retention of tenant {}: {} positions / IPs and {} selfies purged", tenant,
                                n[0], n[1]);
                    }
                });
            } catch (RuntimeException e) {
                log.error("Check-in retention purge of tenant {} failed: {}", tenant, e.toString());
            }
        }
    }
}
