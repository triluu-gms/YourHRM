package vn.yourhrm.saas.internal.application.billing;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.billing.DunningPolicy;
import vn.yourhrm.saas.internal.domain.billing.DunningPolicy.Step;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Automated dunning (BR-SAAS-017, BRD P5): every night, for each tenant with an issued invoice past its due date, the
 * steps of its contract (default D+1 / D+15 reminder, D+30 read-only, D+60 locked, {@link DunningPolicy}) counted
 * from the due date of the oldest unpaid invoice are taken once each ({@code saas.dunning_event}). Steps missed while
 * the job did not run are recorded, but only the latest one sends an e-mail and only the strongest suspension is
 * applied. Suspension goes through the tenant state machine (SUSPENDED + READ_ONLY / LOCKED; the allow-list stays
 * open, BR-SAAS-017 / ADR-0011) and only from ACTIVE or a weaker suspension; a TRIAL, TERMINATING … tenant is
 * skipped. When payment leaves nothing overdue, {@link #reactivate} puts a tenant that dunning suspended back to
 * ACTIVE at once (P5: within 15 minutes).
 *
 * <p>The running subscription follows the same standing: PAST_DUE while an invoice is overdue, ACTIVE again once
 * nothing is (at payment, after its commit, and reconciled every night). PAST_DUE keeps the capabilities; only the
 * tenant state restricts access. Written through the SaaS pool in the tenant's context: the row audit of
 * {@code saas.subscription} names the system, as the platform pool may only write rows attributed to an operator.
 */
@Service
@Order(10)
public class DunningService implements BillingJobs.NightlyStep {

    private static final Logger log = LoggerFactory.getLogger(DunningService.class);

    /** From this many days overdue the Tenant Owner is told and the admins see a banner (D-dev1-13). */
    public static final int WARNING_DAYS = 15;

    public record DunningReport(LocalDate day, int tenants, int steps, List<String> errors) {
    }

    public record DunningEvent(UUID invoiceId, int stepDay, String action, int daysOverdue, String outcome,
            String detail, Instant occurredAt) {
    }

    private final InvoiceStore invoices;
    private final TenantStore tenants;
    private final BillingProfileService profiles;
    private final TenantLifecycleService lifecycle;
    private final BillingNotices notices;
    private final PlatformAudit audit;
    private final PlatformDb db;
    private final TransactionTemplate tx;
    private final SaasDb saas;
    private final TransactionTemplate saasTx;

    public DunningService(InvoiceStore invoices, TenantStore tenants, BillingProfileService profiles,
            TenantLifecycleService lifecycle, BillingNotices notices, PlatformAudit audit, PlatformDb db,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm, SaasDb saas,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm) {
        this.invoices = invoices;
        this.tenants = tenants;
        this.profiles = profiles;
        this.lifecycle = lifecycle;
        this.notices = notices;
        this.audit = audit;
        this.db = db;
        this.tx = new TransactionTemplate(tm);
        this.saas = saas;
        this.saasTx = new TransactionTemplate(saasTm);
    }

    @Override
    public String name() {
        return "dunning";
    }

    @Override
    public DunningReport run(LocalDate today) {
        List<UUID> overdue = tx.execute(s -> invoices.tenantsOverdue(today));
        int steps = 0;
        List<String> errors = new ArrayList<>();
        for (UUID t : overdue == null ? List.<UUID>of() : overdue) {
            try {
                Integer n = tx.execute(s -> step(t, today));
                steps += n == null ? 0 : n;
                standing(t, true);
            } catch (RuntimeException e) {
                errors.add(t + ": " + e.getMessage());
                log.warn("Dunning of tenant {} on {} failed", t, today, e);
            }
        }
        // a PAST_DUE subscription whose tenant has nothing overdue any more (paid, credited, cancelled) is ACTIVE again
        List<UUID> pastDue = tx.execute(s -> db.jdbc()
                .sql("select distinct tenant_id from saas.subscription where status = 'PAST_DUE'").query(UUID.class)
                .list());
        for (UUID t : pastDue == null ? List.<UUID>of() : pastDue) {
            if (overdue != null && overdue.contains(t)) {
                continue;
            }
            try {
                standing(t, false);
            } catch (RuntimeException e) {
                errors.add(t + ": " + e.getMessage());
                log.warn("Subscription standing of tenant {} on {} failed", t, today, e);
            }
        }
        return new DunningReport(today, overdue == null ? 0 : overdue.size(), steps, List.copyOf(errors));
    }

    /** Takes the steps reached by the tenant on {@code today}; returns how many were recorded. */
    int step(UUID tenantId, LocalDate today) {
        InvoiceRow oldest = invoices.unpaid(tenantId).stream().filter(i -> i.dueDate().isBefore(today)).findFirst()
                .orElse(null);
        if (oldest == null) {
            return 0;
        }
        long days = ChronoUnit.DAYS.between(oldest.dueDate(), today);
        List<Step> due = new ArrayList<>();
        for (Step s : profiles.steps(tenantId)) {
            if (s.day() <= days && !taken(tenantId, oldest.id(), s.day())) {
                due.add(s);
            }
        }
        if (due.isEmpty()) {
            return 0;
        }
        String suspension = DunningPolicy.suspension(due, days);
        String suspendOutcome = null;
        String suspendDetail = null;
        if (suspension != null) {
            String[] r = suspend(tenantId, suspension, oldest, days);
            suspendOutcome = r[0];
            suspendDetail = r[1];
        }
        Step last = due.getLast();
        for (Step s : due) {
            boolean isLast = s == last;
            String outcome;
            String detail;
            if (DunningPolicy.REMIND.equals(s.action())) {
                outcome = isLast ? "DONE" : "SKIPPED";
                detail = isLast ? null : "superseded by a later step";
            } else if (s.action().equals(suspension)) {
                outcome = suspendOutcome;
                detail = suspendDetail;
            } else {
                outcome = "SKIPPED";
                detail = "superseded by " + suspension;
            }
            record(tenantId, oldest.id(), s.day(), s.action(), (int) days, outcome, detail);
        }
        notices.send(tenantId, "DUNNING_" + last.action(), oldest.id(), oldest.buyerEmail(),
                "Nhắc thanh toán hóa đơn " + oldest.invoiceNo() + " / Payment reminder",
                """
                        Kính gửi %s,

                        Hóa đơn %s (hạn thanh toán %s) đã quá hạn %d ngày, số tiền còn phải trả %s VND.
                        Nội dung chuyển khoản: %s.%s

                        Invoice %s (due %s) is %d days overdue; %s VND remain to be paid (transfer reference %s).
                        """.formatted(oldest.buyerName(), oldest.invoiceNo(), oldest.dueDate(), days,
                        oldest.balance().toBigInteger(), oldest.paymentRef(),
                        suspension == null ? "" : "\nTài khoản đã bị tạm ngưng ("
                                + (DunningPolicy.SUSPEND_LOCKED.equals(suspension) ? "khóa" : "chỉ đọc")
                                + ") cho đến khi thanh toán.",
                        oldest.invoiceNo(), oldest.dueDate(), days, oldest.balance().toBigInteger(),
                        oldest.paymentRef()));
        // D-dev1-13: from the warning step (D+15) and on read-only / locked, the Tenant Owner is told too
        String owner = tenants.activations(tenantId).stream().map(TenantStore.Activation::email)
                .filter(e -> e != null && !e.isBlank()).reduce((a, b) -> b).orElse(null);
        if ((days >= WARNING_DAYS || suspension != null) && owner != null
                && !owner.equalsIgnoreCase(oldest.buyerEmail())) {
            notices.send(tenantId, "DUNNING_OWNER_" + last.action(), oldest.id(), owner,
                    "Thuê bao YourHRM quá hạn thanh toán / Your YourHRM subscription is overdue",
                    """
                            Hóa đơn %s đã quá hạn %d ngày (còn phải trả %s VND).%s
                            Vui lòng nhắc bộ phận kế toán thanh toán, hoặc thanh toán trực tuyến trong mục Thuê bao.

                            Invoice %s is %d days overdue (%s VND remain). Please have it paid, or pay online under
                            Subscription.
                            """.formatted(oldest.invoiceNo(), days, oldest.balance().toBigInteger(),
                            suspension == null ? "" : " Tài khoản đã bị tạm ngưng ("
                                    + (DunningPolicy.SUSPEND_LOCKED.equals(suspension) ? "khóa" : "chỉ đọc") + ").",
                            oldest.invoiceNo(), days, oldest.balance().toBigInteger()));
        }
        return due.size();
    }

    /** Returns {outcome, detail}. */
    private String[] suspend(UUID tenantId, String action, InvoiceRow invoice, long days) {
        TenantRow t = tenants.tenant(tenantId).orElseThrow();
        String mode = DunningPolicy.SUSPEND_LOCKED.equals(action) ? TenantLifecycle.LOCKED : TenantLifecycle.READ_ONLY;
        boolean fromActive = TenantLifecycle.ACTIVE.equals(t.state());
        boolean stronger = TenantLifecycle.SUSPENDED.equals(t.state()) && TenantLifecycle.READ_ONLY.equals(
                t.suspensionMode()) && TenantLifecycle.LOCKED.equals(mode);
        if (!fromActive && !stronger) {
            return new String[] {"SKIPPED", "tenant is " + t.state()
                    + (t.suspensionMode() == null ? "" : "_" + t.suspensionMode())};
        }
        lifecycle.transition(tenantId, new Status(TenantLifecycle.SUSPENDED, mode),
                "Dunning: invoice " + invoice.invoiceNo() + " " + days + " days overdue", true);
        invoices.setDunningSuspended(tenantId, true);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("invoiceNo", invoice.invoiceNo());
        detail.put("daysOverdue", days);
        detail.put("mode", mode);
        audit.record("DUNNING_SUSPENDED", tenantId, detail);
        return new String[] {"DONE", null};
    }

    /**
     * Inside the payment's platform transaction: a tenant that dunning suspended and that no longer has an overdue
     * invoice goes back to ACTIVE. Returns true when it did.
     */
    public boolean reactivate(UUID tenantId, UUID paidInvoiceId, LocalDate today) {
        boolean overdue = invoices.unpaid(tenantId).stream().anyMatch(i -> i.dueDate().isBefore(today));
        if (!overdue) {
            afterCommit(() -> standing(tenantId, false));
        }
        if (overdue || invoices.profile(tenantId).map(InvoiceStore.Profile::dunningSuspendedAt).isEmpty()) {
            return false;
        }
        TenantRow t = tenants.tenant(tenantId).orElseThrow();
        invoices.setDunningSuspended(tenantId, false);
        if (!TenantLifecycle.SUSPENDED.equals(t.state())) {
            return false;
        }
        lifecycle.transition(tenantId, new Status(TenantLifecycle.ACTIVE, null), "Payment received: dunning lifted",
                true);
        if (!taken(tenantId, paidInvoiceId, 0)) {
            record(tenantId, paidInvoiceId, 0, "REACTIVATE", 0, "DONE", null);
        }
        audit.record("DUNNING_REACTIVATED", tenantId, Map.of("invoiceId", paidInvoiceId.toString()));
        return true;
    }

    /**
     * The running subscription's standing: {@code overdue} moves ACTIVE to PAST_DUE, otherwise PAST_DUE goes back to
     * ACTIVE. Returns the rows changed (TRIAL, CANCELLED, EXPIRED are never touched).
     */
    int standing(UUID tenantId, boolean overdue) {
        String from = overdue ? "ACTIVE" : "PAST_DUE";
        String to = overdue ? "PAST_DUE" : "ACTIVE";
        try {
            Integer n = TenantContext.callWith(new TenantContext(tenantId, null, "dunning", "dunning:" + tenantId, null),
                    () -> saasTx.execute(s -> saas.jdbc()
                            .sql("update saas.subscription set status = :to where status = :from")
                            .param("to", to).param("from", from).update()));
            if (n != null && n > 0) {
                log.info("Tenant {}: {} subscription(s) {} -> {}", tenantId, n, from, to);
            }
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void afterCommit(Runnable r) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            r.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    r.run();
                } catch (RuntimeException e) {
                    // the nightly run reconciles it
                    log.warn("Subscription standing after payment failed: {}", e.getMessage());
                }
            }
        });
    }

    @PlatformTransactional(readOnly = true)
    public List<DunningEvent> events(UUID tenantId) {
        return db.jdbc().sql("""
                        select invoice_id, step_day, action, days_overdue, outcome, detail, occurred_at
                          from saas.dunning_event where tenant_id = :t order by occurred_at desc, step_day desc""")
                .param("t", tenantId)
                .query((rs, n) -> new DunningEvent(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3),
                        rs.getInt(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant()))
                .list();
    }

    private boolean taken(UUID tenantId, UUID invoiceId, int day) {
        return db.jdbc().sql("""
                        select exists (select 1 from saas.dunning_event
                                        where tenant_id = :t and invoice_id = :i and step_day = :d)""")
                .param("t", tenantId).param("i", invoiceId).param("d", day).query(Boolean.class).single();
    }

    private void record(UUID tenantId, UUID invoiceId, int day, String action, int days, String outcome,
            String detail) {
        db.jdbc().sql("""
                        insert into saas.dunning_event (tenant_id, invoice_id, step_day, action, days_overdue, outcome,
                               detail)
                        values (:t, :i, :d, :a, :days, :o, :detail)""")
                .param("t", tenantId).param("i", invoiceId).param("d", day).param("a", action).param("days", days)
                .param("o", outcome).param("detail", detail).update();
    }
}
