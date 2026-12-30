package vn.yourhrm.payroll.internal.application.payslip;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayslipJobs;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Publication of payslips (US-PAY-094, BR-PAY-101, decision P15-02) behind {@link PayslipJobs}: issues the payslips of
 * approved runs that have none, then publishes each PENDING payslip whose time has come (its run still APPROVED, PAID or
 * CLOSED; an unlocked run's pending payslips were withdrawn), rendering its PDF first when missing (a payslip without
 * PDF is still published: its content is on ESS). The employee is then notified by {@link PayslipDelivery} (in-app,
 * and e-mail with the protected PDF or a notice with the ESS link, US-PAY-096); when no user is linked to the
 * employment nobody can be notified and the payslip is marked to be printed (R3-05). Each payslip in its own transaction; failures are counted.
 */
@Service
public class PayslipPublisher implements PayslipJobs {

    private static final Logger log = LoggerFactory.getLogger(PayslipPublisher.class);

    private final PayslipStore store;
    private final PayslipService payslips;
    private final PayslipDelivery delivery;
    private final AuthorizationService authz;
    private final TransactionTemplate tx;
    private final EntitlementCheck entitlement;

    PayslipPublisher(PayslipStore store, PayslipService payslips, PayslipDelivery delivery,
            AuthorizationService authz, @Qualifier(PayDb.TX) PlatformTransactionManager payTm,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.store = store;
        this.payslips = payslips;
        this.delivery = delivery;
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
            // no new work where payroll is not entitled today (ended or never subscribed, BR-SAAS-010)
            if (!entitled(entitlement.legalEntityOf("pay.run", run).orElse(null))) {
                continue;
            }
            payslips.onApproved(run);
            issuedRuns++;
        }
        List<Payslip> due = tx.execute(s -> store.due(now));
        int published = 0;
        int print = 0;
        int failures = 0;
        for (Payslip p : due) {
            if (!entitled(p.legalEntityId())) {
                continue;   // stays PENDING; published once payroll is entitled again
            }
            try {
                if (p.documentId() == null) {
                    payslips.render(p.id());
                }
                Integer marked = tx.execute(s -> store.published(p.id(), now));
                if (marked == null || marked == 0) {
                    continue;   // published meanwhile by a concurrent run of the job: delivered by that run
                }
                published++;
                Payslip current = tx.execute(s -> store.find(p.id(), false).orElseThrow());
                PayslipDelivery.Outcome o = delivery.deliver(current, false);
                if (o == PayslipDelivery.Outcome.NO_RECIPIENT) {
                    tx.executeWithoutResult(s -> store.needsPrint(p.id(), true));
                    print++;
                } else if (o == PayslipDelivery.Outcome.FAILED) {
                    failures++;
                }
            } catch (RuntimeException e) {
                failures++;
                log.warn("Payslip {} could not be published or notified", p.id(), e);
            }
        }
        return new Summary(now, issuedRuns, published, print, failures);
    }

    private boolean entitled(UUID legalEntityId) {
        return legalEntityId != null && entitlement.isEnabled("module.pay", legalEntityId);
    }

}
