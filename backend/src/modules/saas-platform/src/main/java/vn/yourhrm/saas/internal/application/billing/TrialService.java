package vn.yourhrm.saas.internal.application.billing;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.billing.TrialStore;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.Campaign;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.TrialTenant;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.Activation;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.TenantRow;

/**
 * Trial expiry (BR-SAAS-005), a nightly step of {@link BillingJobs}: reminders 7 days and 1 day before the trial ends;
 * the day after its last day a TRIAL tenant becomes read-only (SUSPENDED + READ_ONLY) and its offboarding date is set
 * ({@code purge_after_days} of the campaign, default 30); warnings 7 days and 1 day before it; on that date the tenant
 * goes to TERMINATING, where the offboarding / purge flow (Dev2, BR-SAAS-018/019) takes over. A trial converted to a
 * paid plan ({@link #converted}) leaves this flow and, when it had expired, goes back to ACTIVE. Every step is taken
 * once (the notice kinds in {@code saas.billing_notice}), so the job may run again.
 */
@Service
@Order(20)
public class TrialService implements BillingJobs.NightlyStep {

    private static final Logger log = LoggerFactory.getLogger(TrialService.class);

    public record TrialReport(LocalDate day, int trials, int actions, List<String> errors) {
    }

    private final TrialStore store;
    private final TenantStore tenants;
    private final TenantLifecycleService lifecycle;
    private final BillingNotices notices;
    private final PlatformAudit audit;
    private final TransactionTemplate tx;

    public TrialService(TrialStore store, TenantStore tenants, TenantLifecycleService lifecycle,
            BillingNotices notices, PlatformAudit audit, @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.tenants = tenants;
        this.lifecycle = lifecycle;
        this.notices = notices;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
    }

    @Override
    public String name() {
        return "trial";
    }

    @Override
    public TrialReport run(LocalDate today) {
        List<TrialTenant> trials = tx.execute(s -> store.openTrials());
        int actions = 0;
        List<String> errors = new ArrayList<>();
        for (TrialTenant t : trials == null ? List.<TrialTenant>of() : trials) {
            try {
                Integer n = tx.execute(s -> step(t, today));
                actions += n == null ? 0 : n;
            } catch (RuntimeException e) {
                errors.add(t.tenantId() + ": " + e.getMessage());
                log.warn("Trial step of tenant {} failed", t.tenantId(), e);
            }
        }
        return new TrialReport(today, trials == null ? 0 : trials.size(), actions, List.copyOf(errors));
    }

    int step(TrialTenant t, LocalDate today) {
        TenantRow tenant = tenants.tenant(t.tenantId()).orElseThrow();
        String to = owner(t.tenantId());
        int n = 0;
        if (t.expiredOn() == null) {
            long left = java.time.temporal.ChronoUnit.DAYS.between(today, t.trialEndsOn());
            if ((left == 7 || left == 1) && once(t, "TRIAL_ENDING_" + left, to, "Bản dùng thử YourHRM sắp hết hạn / "
                    + "Your trial ends soon", """
                            Bản dùng thử của bạn sẽ kết thúc vào ngày %s (còn %d ngày). Chọn gói trả phí trong mục
                            Thuê bao để tiếp tục sử dụng mà không gián đoạn.

                            Your trial ends on %s (%d days left). Choose a paid plan under Subscription to keep going.
                            """.formatted(t.trialEndsOn(), left, t.trialEndsOn(), left))) {
                n++;
            }
            if (today.isAfter(t.trialEndsOn()) && TenantLifecycle.TRIAL.equals(tenant.state())) {
                Campaign c = store.campaign(t.campaignCode()).orElse(null);
                LocalDate purgeOn = today.plusDays(c == null ? 30 : c.purgeAfterDays());
                lifecycle.transition(t.tenantId(), new Status(TenantLifecycle.SUSPENDED, TenantLifecycle.READ_ONLY),
                        "Trial ended on " + t.trialEndsOn(), true);
                store.expired(t.tenantId(), today, purgeOn);
                audit.record("TRIAL_EXPIRED", t.tenantId(), Map.of("purgeOn", purgeOn.toString()));
                once(t, "TRIAL_EXPIRED", to, "Bản dùng thử YourHRM đã hết hạn / Your trial has ended", """
                        Bản dùng thử đã kết thúc; dữ liệu chuyển sang chỉ đọc. Nếu không chuyển sang gói trả phí,
                        tài khoản sẽ bị xóa từ ngày %s.

                        Your trial has ended and the data is read-only. Unless you choose a paid plan, the account
                        will be deleted from %s.
                        """.formatted(purgeOn, purgeOn));
                n++;
            }
            return n;
        }
        if (t.purgeOn() == null) {
            return n;
        }
        long untilPurge = java.time.temporal.ChronoUnit.DAYS.between(today, t.purgeOn());
        if ((untilPurge == 7 || untilPurge == 1) && once(t, "PURGE_WARNING_" + untilPurge, to,
                "Dữ liệu dùng thử YourHRM sắp bị xóa / Trial data will be deleted", """
                        Dữ liệu bản dùng thử sẽ bị xóa sau %d ngày (ngày %s). Hãy xuất dữ liệu hoặc chọn gói trả phí.

                        Your trial data will be deleted in %d days (%s). Export it or choose a paid plan.
                        """.formatted(untilPurge, t.purgeOn(), untilPurge, t.purgeOn()))) {
            n++;
        }
        if (!today.isBefore(t.purgeOn()) && TenantLifecycle.SUSPENDED.equals(tenant.state())) {
            lifecycle.transition(t.tenantId(), new Status(TenantLifecycle.TERMINATING, null),
                    "Trial not converted; offboarding from " + t.purgeOn(), true);
            audit.record("TRIAL_OFFBOARDING", t.tenantId(), Map.of("purgeOn", t.purgeOn().toString()));
            n++;
        }
        return n;
    }

    /**
     * Inside the plan change's platform transaction: the trial became a paid subscription. An expired (read-only)
     * trial goes back to ACTIVE. Returns true when the tenant was a trial tenant.
     */
    public boolean converted(UUID tenantId) {
        Optional<TrialTenant> t = store.trial(tenantId);
        if (t.isEmpty() || t.get().convertedAt() != null) {
            return false;
        }
        store.converted(tenantId);
        TenantRow tenant = tenants.tenant(tenantId).orElseThrow();
        if (TenantLifecycle.SUSPENDED.equals(tenant.state()) && t.get().expiredOn() != null) {
            lifecycle.transition(tenantId, new Status(TenantLifecycle.ACTIVE, null),
                    "Expired trial converted to a paid plan", true);
        }
        audit.record("TRIAL_CONVERTED", tenantId, Map.of("campaign", t.get().campaignCode()));
        return true;
    }

    /** The bound tenant's trial, for the owner's banner (empty when not a trial tenant). */
    @SaasTransactional(readOnly = true)
    public Optional<TrialTenant> own() {
        return store.ownTrial();
    }

    private boolean once(TrialTenant t, String kind, String to, String subject, String body) {
        if (store.noticeSent(t.tenantId(), kind)) {
            return false;
        }
        notices.send(t.tenantId(), kind, t.tenantId(), to, subject, body);
        return true;
    }

    private String owner(UUID tenantId) {
        return tenants.activations(tenantId).stream().map(Activation::email).filter(e -> e != null && !e.isBlank())
                .reduce((a, b) -> b).orElse(null);
    }
}
