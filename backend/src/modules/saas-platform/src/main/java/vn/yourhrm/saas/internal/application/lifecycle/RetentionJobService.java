package vn.yourhrm.saas.internal.application.lifecycle;

import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.Hold;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore.Item;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore.Policy;
import vn.yourhrm.saas.internal.infra.lifecycle.RetentionRunStore.Run;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.RetentionHandler;
import vn.yourhrm.shared.common.privacy.RetentionHandler.Request;
import vn.yourhrm.shared.common.privacy.RetentionHandler.Result;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The retention job (BR-SAAS-082): for every effective policy of the tenant (its override of a category, else the
 * global row of the register, US-SAAS-039), the cut-off is {@code as-of − retention period} — never shorter than the
 * statutory floor (checked by the register and here) — and every {@link RetentionHandler} of the category applies the
 * policy's action to its records past the cut-off. Legal holds: a TENANT hold stops the run, a CATEGORY hold skips the
 * category (HELD), SUBJECT holds are passed to the handlers. Categories without a handler are reported NO_HANDLER (a gap
 * the DPO sees). Every run is kept with an item per category × handler ({@code saas.retention_run[_item]}).
 *
 * <p>Dry run by default: the nightly job applies only when {@code yhrm.saas.lifecycle.retention-apply} is true, and a
 * manual apply by the DPO is refused otherwise ({@code retention-apply-disabled}). Even then a category is applied
 * only when its effective policy has {@code apply_enabled} (D-dev2-12, switched on per category once PO + DPO agree);
 * otherwise its item is APPLY_DISABLED with the counts.
 */
@Service
public class RetentionJobService {

    private static final Logger log = LoggerFactory.getLogger(RetentionJobService.class);
    private static final int MAX_DETAIL = 300;

    public record RunView(Run run, List<Item> items) {
    }

    private final RetentionRunStore store;
    private final OffboardingStore holds;
    private final List<RetentionHandler> handlers;
    private final BusinessClock clock;
    private final TransactionTemplate saasTx;
    private final TransactionTemplate platformTx;
    private final PlatformDb platformDb;
    private final boolean applyEnabled;

    public RetentionJobService(RetentionRunStore store, OffboardingStore holds, List<RetentionHandler> handlers,
            BusinessClock clock, @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm, PlatformDb platformDb,
            @Value("${yhrm.saas.lifecycle.retention-apply:false}") boolean applyEnabled) {
        this.store = store;
        this.holds = holds;
        this.handlers = handlers;
        this.clock = clock;
        this.saasTx = new TransactionTemplate(saasTm);
        this.platformTx = new TransactionTemplate(platformTm);
        this.platformDb = platformDb;
        this.applyEnabled = applyEnabled;
    }

    /** A manual run by the DPO (bound tenant): dry run, or apply when the platform allows it. */
    public RunView runManually(boolean dryRun) {
        if (!dryRun && !applyEnabled) {
            throw ApiException.conflict("retention-apply-disabled",
                    "Applying the retention job is not enabled yet: run it as a dry run");
        }
        UUID run = run(dryRun, "MANUAL", TenantContext.current().userAccountId());
        return view(run);
    }

    public List<Run> runs(Integer limit) {
        return saasTx.execute(st -> store.runs(limit == null ? 20 : Math.clamp(limit, 1, 100)));
    }

    public RunView view(UUID id) {
        return saasTx.execute(st -> new RunView(store.run(id).orElseThrow(() -> ApiException.notFound("retention run",
                id)), store.items(id)));
    }

    /** The nightly pass over every live tenant; returns the number of tenants run. */
    public int runAllTenants() {
        List<UUID> tenants = call(() -> platformTx.execute(st -> platformDb.jdbc().sql("""
                        select id from saas.tenant where state in ('TRIAL','ACTIVE','SUSPENDED') order by id""")
                .query(UUID.class).list()));
        int n = 0;
        for (UUID t : tenants) {
            try {
                TenantContext.callWith(new TenantContext(t, null, "retention-job", null, null),
                        () -> run(!applyEnabled, "SCHEDULED", null));
                n++;
            } catch (Exception e) {
                log.error("Retention job of tenant {} failed", t, e);
            }
        }
        return n;
    }

    /** One run in the bound tenant; returns its id. */
    UUID run(boolean dryRun, String trigger, UUID by) {
        LocalDate asOf = clock.today();
        record Setup(UUID run, List<Policy> policies, List<Hold> holds) {
        }
        Setup s = saasTx.execute(st -> new Setup(store.insertRun(dryRun, trigger, by, asOf), store.effectivePolicies(),
                holds.holds(true)));
        long eligible = 0;
        long applied = 0;
        long held = 0;
        boolean tenantHold = s.holds().stream().anyMatch(h -> "TENANT".equals(h.scope()));
        Set<String> heldCategories = new HashSet<>();
        Set<UUID> heldSubjects = new HashSet<>();
        for (Hold h : s.holds()) {
            if ("CATEGORY".equals(h.scope())) {
                heldCategories.add(h.dataCategory());
            } else if ("SUBJECT".equals(h.scope())) {
                heldSubjects.add(h.subjectId());
            }
        }
        List<Object[]> items = new ArrayList<>();
        for (Policy p : s.policies()) {
            Period period = Period.parse(p.retentionPeriod());
            if (p.legalFloor() != null) {
                Period floor = Period.parse(p.legalFloor());
                if (period.toTotalMonths() * 31 + period.getDays() < floor.toTotalMonths() * 31 + floor.getDays()) {
                    period = floor;     // never shorter than the statutory floor
                }
            }
            LocalDate cutoff = asOf.minus(period);
            List<RetentionHandler> mine = handlers.stream().filter(h -> h.categories().contains(p.category())).toList();
            if (tenantHold || heldCategories.contains(p.category())) {
                items.add(new Object[] {p, null, cutoff, "HELD", 0L, 0L, 0L,
                        tenantHold ? "tenant legal hold" : "category legal hold"});
                continue;
            }
            if (mine.isEmpty()) {
                items.add(new Object[] {p, null, cutoff, "NO_HANDLER", 0L, 0L, 0L, "no module applies this category"});
                continue;
            }
            // D-dev2-12: applied only when the category itself is switched on, otherwise counted
            boolean countOnly = dryRun || !p.applyEnabled();
            String outcome = dryRun ? "DRY_RUN" : countOnly ? "APPLY_DISABLED" : "APPLIED";
            for (RetentionHandler h : mine) {
                try {
                    Result r = h.apply(new Request(p.category(), p.action(), p.anchorEvent(), cutoff, heldSubjects,
                            countOnly));
                    eligible += r.eligible();
                    applied += r.applied();
                    held += r.held();
                    items.add(new Object[] {p, h.module(), cutoff, outcome, r.eligible(),
                            r.applied(), r.held(), cut(r.detail())});
                } catch (RuntimeException e) {
                    log.warn("Retention handler {} failed on {}: {}", h.module(), p.category(),
                            e.getClass().getSimpleName());
                    items.add(new Object[] {p, h.module(), cutoff, "FAILED", 0L, 0L, 0L,
                            cut(e.getClass().getSimpleName() + ": " + e.getMessage())});
                }
            }
        }
        long e = eligible;
        long a = applied;
        long hd = held;
        boolean failed = items.stream().anyMatch(i -> "FAILED".equals(i[3]));
        saasTx.executeWithoutResult(st -> {
            for (Object[] i : items) {
                Policy p = (Policy) i[0];
                store.insertItem(s.run(), p.category(), (String) i[1], p.action(), p.anchorEvent(),
                        p.retentionPeriod(), (LocalDate) i[2], (String) i[3], (Long) i[4], (Long) i[5], (Long) i[6],
                        (String) i[7]);
            }
            store.finishRun(s.run(), failed ? "FAILED" : "COMPLETED", e, a, hd,
                    failed ? "a handler failed" : null);
        });
        return s.run();
    }

    private static String cut(String s) {
        return s == null ? null : s.length() > MAX_DETAIL ? s.substring(0, MAX_DETAIL) : s;
    }

    private static <T> T call(java.util.concurrent.Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call("retention-job", op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void validate(String iso) {
        try {
            Period.parse(iso);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(iso);
        }
    }

    static Map<String, Object> none() {
        return Map.of();
    }
}
