package vn.yourhrm.payroll.internal.application.paygroup;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollReminderJobs;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.DuePeriod;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Pay calendar reminders (US-PAY-019) behind {@link PayrollReminderJobs}: each period of a published calendar, before
 * approval, whose approval deadline is {@code pay.reminder_approval_days} days after {@code today}, and again on the
 * deadline itself, reminds the holders of {@code pay.paygroup.update} for the legal entity. Reads run in one
 * read-only Payroll transaction; each notification is sent on its own, a failure is logged and counted.
 */
@Service
public class PayCalendarReminderService implements PayrollReminderJobs {

    private static final Logger log = LoggerFactory.getLogger(PayCalendarReminderService.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    /** The largest reminder lead the setting is honoured for. */
    static final int MAX_LEAD_DAYS = 60;

    private final PayGroupStore store;
    private final Notifications notifications;
    private final Settings settings;
    private final AuthorizationService authz;
    private final TransactionTemplate readTx;

    public PayCalendarReminderService(PayGroupStore store, Notifications notifications, Settings settings,
            AuthorizationService authz, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.store = store;
        this.notifications = notifications;
        this.settings = settings;
        this.authz = authz;
        this.readTx = new TransactionTemplate(payTm);
        this.readTx.setReadOnly(true);
    }

    /** The manual run (until the job scheduler exists): needs {@code pay.reminder.run} tenant-wide. */
    public Summary runInScope(LocalDate today) {
        if (!authz.hasTenantWidePermission(PayrollPermissions.REMINDER_RUN)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "Running the reminders needs pay.reminder.run for the whole tenant");
        }
        return runDaily(today);
    }

    @Override
    public Summary runDaily(LocalDate today) {
        List<DuePeriod> due = readTx.execute(s -> store.approvalDue(today, today.plusDays(MAX_LEAD_DAYS)));
        Map<UUID, Long> lead = new HashMap<>();
        int sent = 0;
        int failures = 0;
        for (DuePeriod p : due) {
            long n = lead.computeIfAbsent(p.legalEntityId(), le -> settings.longValue(
                    PayrollNotifications.SETTING_APPROVAL_DAYS, new Settings.Scope(le, null), today));
            if (n <= 0 || !(p.approvalDeadline().equals(today.plusDays(n)) || p.approvalDeadline().equals(today))) {
                continue;
            }
            try {
                notifications.send(request(p, today));
                sent++;
            } catch (RuntimeException e) {
                failures++;
                log.warn("Approval reminder of pay period {} could not be sent", p.id(), e);
            }
        }
        return new Summary(today, sent, failures);
    }

    private static SendRequest request(DuePeriod p, LocalDate today) {
        return new SendRequest(PayrollNotifications.APPROVAL_DUE, "pay",
                new Recipients(null, List.of(Audience.permission(PayrollPermissions.PAYGROUP_UPDATE,
                        new AuthorizationTarget.LegalEntity(p.legalEntityId())))),
                Map.of("payGroup", p.payGroupCode(), "periodStart", VN_DATE.format(p.periodStart()),
                        "periodEnd", VN_DATE.format(p.periodEnd()),
                        "approvalDeadline", VN_DATE.format(p.approvalDeadline()),
                        "payDate", VN_DATE.format(p.payDate())),
                "pay.pay_period", p.id(), "/payroll/pay-groups/" + p.payGroupId() + "/calendars/"
                        + p.periodEnd().getYear(),
                "pay-approval-due:" + p.id() + ":" + today, null);
    }
}
