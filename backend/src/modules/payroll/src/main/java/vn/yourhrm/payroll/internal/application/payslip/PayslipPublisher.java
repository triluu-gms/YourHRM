package vn.yourhrm.payroll.internal.application.payslip;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayslipJobs;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Publication of payslips (US-PAY-094, BR-PAY-101, decision P15-02) behind {@link PayslipJobs}: issues the payslips of
 * approved runs that have none, then publishes each PENDING payslip whose time has come (its run still APPROVED, PAID or
 * CLOSED; an unlocked run's pending payslips were withdrawn), rendering its PDF first when missing (a payslip without
 * PDF is still published: its content is on ESS). The employee is notified in-app through Core
 * ({@code pay.PayslipPublished}, deep link to ESS); when no user is linked to the employment nobody can be notified
 * and the payslip is marked to be printed (R3-05). Each payslip in its own transaction; failures are counted.
 */
@Service
public class PayslipPublisher implements PayslipJobs {

    private static final Logger log = LoggerFactory.getLogger(PayslipPublisher.class);
    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    private final PayslipStore store;
    private final PayslipService payslips;
    private final Notifications notifications;
    private final AuthorizationService authz;
    private final TransactionTemplate tx;

    PayslipPublisher(PayslipStore store, PayslipService payslips, Notifications notifications,
            AuthorizationService authz, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.store = store;
        this.payslips = payslips;
        this.notifications = notifications;
        this.authz = authz;
        this.tx = new TransactionTemplate(payTm);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** The manual run (until the job scheduler exists): needs {@code pay.payslip.send} for the whole tenant. */
    public Summary publishInScope(Instant now) {
        if (!authz.hasTenantWidePermission(PayrollPermissions.PAYSLIP_SEND)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "Publishing the payslips needs pay.payslip.send for the whole tenant");
        }
        return publishDue(now);
    }

    @Override
    public Summary publishDue(Instant now) {
        List<UUID> runs = tx.execute(s -> store.approvedRunsWithoutPayslips());
        int issuedRuns = 0;
        for (UUID run : runs) {
            payslips.onApproved(run);
            issuedRuns++;
        }
        List<Payslip> due = tx.execute(s -> store.due(now));
        int published = 0;
        int print = 0;
        int failures = 0;
        for (Payslip p : due) {
            try {
                if (p.documentId() == null) {
                    payslips.render(p.id());
                }
                tx.executeWithoutResult(s -> store.published(p.id(), now));
                published++;
                if (!notify(p)) {
                    tx.executeWithoutResult(s -> store.needsPrint(p.id(), true));
                    print++;
                }
            } catch (RuntimeException e) {
                failures++;
                log.warn("Payslip {} could not be published or notified", p.id(), e);
            }
        }
        return new Summary(now, issuedRuns, published, print, failures);
    }

    /** Notifies the employee; false when no user is linked to the employment (nobody to notify). */
    boolean notify(Payslip p) {
        Notifications.SendResult r = notifications.send(new SendRequest(PayslipNotifications.PUBLISHED, "pay",
                new Recipients(null, List.of(Audience.employee(p.employmentId()))),
                Map.of("period", MONTH.format(p.periodMonth())), "pay.payslip", p.id(), deepLink(p),
                "pay-payslip-published:" + p.id(), null));
        return !r.notificationIds().isEmpty() || !r.deduplicated().isEmpty();
    }

    static String deepLink(Payslip p) {
        return "/ess/payroll/payslips/" + p.id();
    }
}
