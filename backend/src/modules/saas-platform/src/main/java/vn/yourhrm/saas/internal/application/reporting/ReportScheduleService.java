package vn.yourhrm.saas.internal.application.reporting;

import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.domain.reporting.ReportScheduleCalendar;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ScheduleData;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ScheduleRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Scheduled reports (BR-SAAS-048): a user schedules a catalogue report they may export, daily / weekly / monthly at a
 * Vietnam time. Each run queues a background export AS THE OWNER ({@link ReportExportService}), so the owner's
 * permissions, data scope and masking at run time apply, the file lands in "My exports" (7 days) and the owner is
 * notified in-app (or by the notification centre's e-mail, link only: no file is attached, D-dev2-15). The schedule
 * belongs to its owner: only they list, change or pause it. Delivery to other recipients and to SFTP, and the
 * "on payroll close" trigger, are not offered yet (D-dev2-14, D-dev2-16).
 */
@Service
@org.springframework.core.annotation.Order(10)
public class ReportScheduleService implements LifecycleJobs.LifecycleTask {

    private static final Logger log = LoggerFactory.getLogger(ReportScheduleService.class);
    static final int PER_PASS = 100;

    /** A schedule as the caller enters it ({@code runTime} HH:mm, Vietnam time). */
    public record ScheduleRequest(String name, String reportCode, Map<String, Object> parameters, List<String> columns,
            String format, String lang, String frequency, Integer dayOfWeek, Integer dayOfMonth, String runTime,
            String channel, Boolean active) {
    }

    private final ReportService reports;
    private final ReportExportStore store;
    private final ReportExportService exports;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate platformTx;
    private final tools.jackson.databind.json.JsonMapper json;

    ReportScheduleService(ReportService reports, ReportExportStore store, ReportExportService exports,
            tools.jackson.databind.json.JsonMapper json, @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm) {
        this.reports = reports;
        this.store = store;
        this.exports = exports;
        this.json = json;
        this.saasTx = new TransactionTemplate(saasTm);
        this.platformTx = new TransactionTemplate(platformTm);
    }

    public List<ScheduleRow> mine() {
        UUID user = requireUser();
        return saasTx.execute(st -> store.schedulesOf(user));
    }

    public ScheduleRow create(ScheduleRequest request) {
        UUID user = requireUser();
        ScheduleData d = validate(request);
        return saasTx.execute(st -> store.schedule(store.insertSchedule(d, user)).orElseThrow());
    }

    public ScheduleRow update(UUID id, ScheduleRequest request) {
        UUID user = requireUser();
        ScheduleData d = validate(request);
        return saasTx.execute(st -> {
            own(id, user);
            store.updateSchedule(id, d, user);
            return store.schedule(id).orElseThrow();
        });
    }

    /** Pauses or resumes; a resumed schedule runs at its next slot from now. */
    public ScheduleRow setActive(UUID id, boolean active) {
        UUID user = requireUser();
        return saasTx.execute(st -> {
            ScheduleRow s = own(id, user);
            Instant next = active ? ReportScheduleCalendar.next(s.frequency(), s.dayOfWeek(), s.dayOfMonth(),
                    s.runTime(), Instant.now()) : null;
            store.updateSchedule(id, new ScheduleData(s.name(), s.reportCode(), s.parameters(), s.columns(),
                    s.format(), s.lang(), s.frequency(), s.dayOfWeek(), s.dayOfMonth(), s.runTime(), s.channel(),
                    active, next), user);
            return store.schedule(id).orElseThrow();
        });
    }

    /** Queues one export of the schedule now (as its owner, the caller). */
    public ReportExportStore.ExportRow runNow(UUID id) {
        UUID user = requireUser();
        ScheduleRow s = saasTx.execute(st -> own(id, user));
        return exports.request(s.reportCode(), Kind.REPORT, new ExportRequest(params(s), s.format(), s.lang(),
                s.columns()));
    }

    private Map<String, Object> params(ScheduleRow s) {
        return s.parameters() == null ? Map.of() : readMap(s.parameters());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String text) {
        return json.readValue(text, Map.class);
    }

    private ScheduleRow own(UUID id, UUID user) {
        return store.schedule(id).filter(s -> user.equals(s.ownerUser()))
                .orElseThrow(() -> ApiException.notFound("report-schedule", id));
    }

    /** Checks the request in the caller's context; the report must be one they may export. */
    ScheduleData validate(ScheduleRequest r) {
        if (r == null || r.name() == null || r.name().isBlank()) {
            throw ApiException.unprocessable("name-required", "The schedule needs a name");
        }
        if (r.reportCode() == null || r.reportCode().isBlank()) {
            throw ApiException.unprocessable("report-required", "Choose a report");
        }
        String frequency = r.frequency() == null ? "" : r.frequency().strip().toUpperCase(java.util.Locale.ROOT);
        if (!ReportScheduleCalendar.FREQUENCIES.contains(frequency)) {
            throw ApiException.unprocessable("invalid-frequency", "frequency is DAILY, WEEKLY or MONTHLY");
        }
        Integer dow = "WEEKLY".equals(frequency) ? r.dayOfWeek() : null;
        Integer dom = "MONTHLY".equals(frequency) ? r.dayOfMonth() : null;
        if ("WEEKLY".equals(frequency) && (dow == null || dow < 1 || dow > 7)) {
            throw ApiException.unprocessable("invalid-day-of-week", "dayOfWeek is 1 (Monday) .. 7 (Sunday)");
        }
        if ("MONTHLY".equals(frequency) && (dom == null || dom < 1 || dom > 28)) {
            throw ApiException.unprocessable("invalid-day-of-month", "dayOfMonth is 1 .. 28");
        }
        LocalTime time;
        try {
            time = r.runTime() == null || r.runTime().isBlank() ? LocalTime.of(6, 0) : LocalTime.parse(r.runTime());
        } catch (DateTimeParseException e) {
            throw ApiException.unprocessable("invalid-run-time", "runTime is HH:mm");
        }
        String channel = r.channel() == null || r.channel().isBlank() ? "IN_APP"
                : r.channel().strip().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("IN_APP", "EMAIL").contains(channel)) {
            throw ApiException.unprocessable("invalid-channel", "channel is IN_APP or EMAIL");
        }
        ExportRequest e = ReportExportService.normalise(new ExportRequest(r.parameters(), r.format(), r.lang(),
                r.columns()));
        String format = reports.validateExport(r.reportCode().strip(), Kind.REPORT, e);
        boolean active = r.active() == null || r.active();
        Instant next = active ? ReportScheduleCalendar.next(frequency, dow, dom, time, Instant.now()) : null;
        return new ScheduleData(r.name().strip(), r.reportCode().strip(), exports.write(e.parameters()), e.columns(),
                format, e.lang(), frequency, dow, dom, time, channel, active, next);
    }

    // ============================================================================================ runner

    @Override
    public String name() {
        return "reportSchedules";
    }

    /** Queues the export of every due schedule (at most {@value #PER_PASS} per pass); returns how many. */
    @Override
    public int run() {
        int n = 0;
        while (n < PER_PASS && runOnce()) {
            n++;
        }
        return n;
    }

    /** Queues the next due schedule's export and moves it to its next slot; false when none is due. */
    public boolean runOnce() {
        Instant now = Instant.now();
        Optional<UUID> queued = platform(() -> platformTx.execute(st -> store.claimDueSchedule(now).map(s -> {
            Instant next = ReportScheduleCalendar.next(s.frequency(), s.dayOfWeek(), s.dayOfMonth(), s.runTime(),
                    now);
            return store.queueScheduled(s, next);
        })));
        queued.ifPresent(id -> log.info("Scheduled report export {} queued", id));
        return queued.isPresent();
    }

    private static UUID requireUser() {
        UUID user = TenantContext.current().userAccountId();
        if (user == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "user-required", "A schedule needs a tenant user");
        }
        return user;
    }

    private static <T> T platform(Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call("report-schedules", op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
