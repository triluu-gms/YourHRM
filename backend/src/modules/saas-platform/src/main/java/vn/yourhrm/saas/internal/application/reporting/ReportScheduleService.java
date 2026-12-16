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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs;
import vn.yourhrm.saas.internal.application.reporting.ReportService.ExportRequest;
import vn.yourhrm.saas.internal.domain.reporting.ReportScheduleCalendar;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ScheduleData;
import vn.yourhrm.saas.internal.infra.reporting.ReportExportStore.ScheduleRow;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Scheduled reports (BR-SAAS-048): a user schedules a catalogue report they may export, daily / weekly / monthly at a
 * Vietnam time. Each run queues a background export AS THE OWNER ({@link ReportExportService}), so the owner's
 * permissions, data scope and masking at run time apply, the file lands in "My exports" (7 days) and the owner is
 * notified in-app (or by the notification centre's e-mail, link only: no file is attached, D-dev2-15). The schedule
 * belongs to its owner: only they list, change or pause it, and only they receive it (D-dev2-14). Before each run the
 * owner must still be an ACTIVE user who may export the report; otherwise the schedule is paused
 * ({@code PAUSED_OWNER_INELIGIBLE}), the owner is notified and the pause is audited; it is never resumed
 * automatically. SFTP delivery is not offered yet (D-dev2-16).
 */
@Service
@org.springframework.core.annotation.Order(10)
public class ReportScheduleService implements LifecycleJobs.LifecycleTask {

    private static final Logger log = LoggerFactory.getLogger(ReportScheduleService.class);
    static final int PER_PASS = 100;

    /** A schedule as the caller enters it ({@code runTime} HH:mm, Vietnam time). */
    public record ScheduleRequest(String name, String reportCode, Map<String, Object> parameters, List<String> columns,
            String format, String lang, String frequency, Integer dayOfWeek, Integer dayOfMonth, String runTime,
            String channel, Boolean active, UUID legalEntityId) {
    }

    private final ReportService reports;
    private final ReportExportStore store;
    private final ReportExportService exports;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate platformTx;
    private final tools.jackson.databind.json.JsonMapper json;
    private final ObjectProvider<TenantUserDirectory> directory;
    private final ObjectProvider<TenantNotices> notices;
    private final ObjectProvider<ExportAuditTrail> auditTrail;

    ReportScheduleService(ReportService reports, ReportExportStore store, ReportExportService exports,
            tools.jackson.databind.json.JsonMapper json, @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            ObjectProvider<TenantUserDirectory> directory, ObjectProvider<TenantNotices> notices,
            ObjectProvider<ExportAuditTrail> auditTrail) {
        this.directory = directory;
        this.notices = notices;
        this.auditTrail = auditTrail;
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
                    active, next, s.legalEntityId()), user);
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
            throw ApiException.unprocessable("invalid-frequency",
                    "frequency is DAILY, WEEKLY, MONTHLY or ON_PAYROLL_CLOSE");
        }
        UUID legalEntity = ReportScheduleCalendar.ON_PAYROLL_CLOSE.equals(frequency) ? r.legalEntityId() : null;
        if (ReportScheduleCalendar.ON_PAYROLL_CLOSE.equals(frequency) && legalEntity == null) {
            throw ApiException.unprocessable("legal-entity-required",
                    "A schedule on payroll close names the legal entity whose payroll triggers it");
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
                format, e.lang(), frequency, dow, dom, time, channel, active, next, legalEntity);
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

    /** What happened to a claimed schedule. */
    private record Outcome(ScheduleRow schedule, UUID exportId, String pausedFor) {
    }

    /**
     * Queues the next due schedule's export and moves it to its next slot, or pauses it when its owner may no longer
     * run it (D-dev2-14); false when none is due.
     */
    public boolean runOnce() {
        Instant now = Instant.now();
        Optional<Outcome> done = platform(() -> platformTx.execute(st -> store.claimDueSchedule(now).map(s -> {
            String refusal = ownerRefusal(s);
            if (refusal != null) {
                store.pauseOwnerIneligible(s.tenantId(), s.id(), refusal);
                return new Outcome(s, null, refusal);
            }
            Instant next = ReportScheduleCalendar.next(s.frequency(), s.dayOfWeek(), s.dayOfMonth(), s.runTime(),
                    now);
            return new Outcome(s, store.queueScheduled(s, next), null);
        })));
        done.ifPresent(o -> {
            if (o.pausedFor() != null) {
                paused(o.schedule(), o.pausedFor());
            } else {
                log.info("Scheduled report export {} queued", o.exportId());
            }
        });
        return done.isPresent();
    }

    /**
     * D-dev2-16: the payroll of {@code legalEntityId} was closed: queues the export of every active ON_PAYROLL_CLOSE
     * schedule of that legal entity in the bound tenant (as its owner, after the owner check; an ineligible owner's
     * schedule is paused instead). Runs in the caller's saas transaction (the consumer's inbox transaction), so a
     * redelivered event queues nothing twice. Returns how many schedules were handled.
     */
    public int runOnPayrollClose(UUID legalEntityId, UUID runId) {
        List<Outcome> outcomes = new java.util.ArrayList<>();
        for (ScheduleRow s : store.payrollCloseSchedules(legalEntityId)) {
            String refusal = ownerRefusal(s);
            if (refusal != null) {
                store.pauseOwnerIneligibleHere(s.id(), refusal);
                outcomes.add(new Outcome(s, null, refusal));
            } else {
                outcomes.add(new Outcome(s, store.queueTriggered(s), null));
            }
        }
        Runnable after = () -> outcomes.forEach(o -> {
            if (o.pausedFor() != null) {
                paused(o.schedule(), o.pausedFor());
            } else {
                log.info("Report schedule {} queued export {} on the payroll close of run {}", o.schedule().id(),
                        o.exportId(), runId);
            }
        });
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            after.run();
                        }
                    });
        } else {
            after.run();
        }
        return outcomes.size();
    }

    /**
     * Null when the owner may run the schedule now: an ACTIVE user account who may export the report with their
     * current permissions; otherwise why not ({@code user-<status>} or the report's refusal code).
     */
    String ownerRefusal(ScheduleRow s) {
        TenantContext owner = new TenantContext(s.tenantId(), s.ownerUser(), null, "report-schedule:" + s.id(),
                s.lang());
        TenantUserDirectory dir = directory.getIfAvailable();
        if (dir != null) {
            Optional<TenantUserDirectory.DirectoryUser> u = inContext(owner, () -> dir.find(s.tenantId(),
                    s.ownerUser()));
            if (u.isEmpty()) {
                return "user-missing";
            }
            if (!"ACTIVE".equals(u.get().status())) {
                return "user-" + u.get().status();
            }
        }
        try {
            inContext(owner, () -> reports.validateExport(s.reportCode(), Kind.REPORT,
                    new ExportRequest(params(s), s.format(), s.lang(), s.columns())));
            return null;
        } catch (ApiException e) {
            if (e.status() == HttpStatus.FORBIDDEN || e.status() == HttpStatus.NOT_FOUND) {
                return e.code();
            }
            return null;   // another refusal (e.g. a parameter no longer valid): the export fails and says why
        }
    }

    /** Notifies the owner in-app and records the pause in the tenant audit (as the system, in the tenant). */
    private void paused(ScheduleRow s, String reason) {
        log.info("Report schedule {} of tenant {} paused: owner not eligible ({})", s.id(), s.tenantId(), reason);
        TenantContext system = new TenantContext(s.tenantId(), null, "report-schedule", s.id().toString(), null);
        try {
            ExportAuditTrail trail = auditTrail.getIfAvailable();
            if (trail != null) {
                inContext(system, () -> {
                    trail.record(new ExportAuditTrail.Entry("REPORT_SCHEDULE_PAUSED", "saas", "report_schedule",
                            s.id(), null, false, Map.of("report", s.reportCode(), "owner", s.ownerUser().toString(),
                                    "reason", reason)));
                    return null;
                });
            }
        } catch (RuntimeException e) {
            log.warn("Could not audit the pause of report schedule {}: {}", s.id(), e.getMessage());
        }
        TenantNotices n = notices.getIfAvailable();
        if (n == null) {
            return;
        }
        try {
            inContext(system, () -> n.notifyUsers(new TenantNotices.Notice(TenantNotices.REPORT_SCHEDULE_PAUSED,
                    vn.yourhrm.saas.api.SaasPermissions.REPORT_SCHEDULE_UPDATE,
                    Map.of("schedule", s.name(), "reason", reason), "saas.report_schedule", s.id(),
                    "/saas/report-schedules", "report-schedule-paused:" + s.id() + ":" + Instant.now().toEpochMilli()),
                    List.of(s.ownerUser())));
        } catch (RuntimeException e) {
            log.warn("Could not notify the owner of report schedule {}: {}", s.id(), e.getClass().getSimpleName());
        }
    }

    private static <T> T inContext(TenantContext ctx, Callable<T> op) {
        try {
            return TenantContext.callWith(ctx, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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
