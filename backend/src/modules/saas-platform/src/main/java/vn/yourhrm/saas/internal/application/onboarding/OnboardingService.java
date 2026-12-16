package vn.yourhrm.saas.internal.application.onboarding;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.OnboardingSignals;
import vn.yourhrm.saas.internal.application.golive.GoLiveService;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.ChecklistItem;
import vn.yourhrm.saas.internal.application.golive.GoLiveService.PlanView;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.onboarding.OnboardingStore;
import vn.yourhrm.saas.internal.infra.onboarding.OnboardingStore.StepState;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Onboarding wizard of a new tenant (BR-SAAS-074): company & legal entity → org structure → policies (work schedule,
 * leave, pay calendar) → employee import → user invitations → go-live checklist, with % progress. A step is DONE
 * when the owning module's data says so ({@link OnboardingSignals}: Core, People, T&A, Payroll each count their own
 * set-up), or when the admin marks it done by hand (a module without a signal, e.g. not bought) or skips it; the
 * go-live step follows the go-live plans (signed off = done, else the checklist share). Each step links to the screen
 * where the work is done: the wizard never duplicates those screens.
 */
@Service
public class OnboardingService {

    private static final Logger log = LoggerFactory.getLogger(OnboardingService.class);

    /** The steps, in order: signal key, how many make it done, the screen. */
    public enum Step {
        COMPANY("core.legal_entities", 1, "/core/legal-entities"),
        ORG_STRUCTURE("core.org_units", 1, "/core/org-units"),
        WORK_SCHEDULE("att.schedule_patterns", 1, "/attendance/schedule-patterns"),
        LEAVE_POLICY("att.leave_policies", 1, "/attendance/leave-policies"),
        PAY_CALENDAR("pay.pay_calendars", 1, "/payroll/pay-groups"),
        EMPLOYEE_IMPORT("ppl.employments", 1, "/people/employees"),
        /** The owner alone does not count: at least one more user account. */
        USER_INVITES("core.users", 2, "/core/users"),
        GO_LIVE(null, 0, "/saas/go-live");

        final String signal;
        final long needed;
        final String path;

        Step(String signal, long needed, String path) {
            this.signal = signal;
            this.needed = needed;
            this.path = path;
        }
    }

    /**
     * @param status  DONE | MANUAL_DONE | SKIPPED | TODO
     * @param count   the module's count (null without a signal)
     * @param percent this step's own progress, 0..100 (go-live: its checklist)
     */
    public record StepView(String code, int stepNo, String status, Long count, long needed, boolean signalAvailable,
            int percent, String path, String note, UUID setBy, Instant setAt) {
    }

    public record Progress(List<StepView> steps, int percent, int done, int total, String nextStep) {
    }

    public record StepRequest(String note) {
    }

    private final OnboardingStore store;
    private final ObjectProvider<OnboardingSignals> signals;
    private final ObjectProvider<GoLiveService> golive;

    public OnboardingService(OnboardingStore store, ObjectProvider<OnboardingSignals> signals,
            ObjectProvider<GoLiveService> golive) {
        this.store = store;
        this.signals = signals;
        this.golive = golive;
    }

    @SaasTransactional(readOnly = true)
    public Progress progress() {
        UUID tenant = TenantContext.current().tenantId();
        Map<String, Long> counts = counts();
        Map<String, StepState> states = store.states(tenant).stream()
                .collect(Collectors.toMap(StepState::stepCode, Function.identity()));
        List<StepView> steps = new ArrayList<>();
        int done = 0;
        String next = null;
        for (Step s : Step.values()) {
            StepState st = states.get(s.name());
            Long count = s.signal == null ? null : counts.get(s.signal);
            int percent;
            boolean auto;
            if (s == Step.GO_LIVE) {
                percent = goLivePercent();
                auto = percent == 100;
            } else {
                auto = count != null && count >= s.needed;
                percent = auto ? 100 : 0;
            }
            String status = auto ? "DONE" : st != null ? st.state() : "TODO";
            if (!"TODO".equals(status)) {
                done++;
                percent = 100;
            } else if (next == null) {
                next = s.name();
            }
            steps.add(new StepView(s.name(), s.ordinal() + 1, status, count, s.needed,
                    s == Step.GO_LIVE || counts.containsKey(s.signal), percent, s.path,
                    st == null ? null : st.note(), st == null ? null : st.setBy(), st == null ? null : st.setAt()));
        }
        int total = Step.values().length;
        return new Progress(steps, done * 100 / total, done, total, next);
    }

    /** The admin states the step is done (by hand) or skips it. */
    @SaasTransactional
    public Progress mark(String code, String state, StepRequest r) {
        Step s = step(code);
        String note = r == null || r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if (note != null && note.length() > 500) {
            throw ApiException.unprocessable("onboarding-note-too-long", "At most 500 characters");
        }
        if ("SKIPPED".equals(state) && note == null) {
            throw ApiException.unprocessable("onboarding-skip-reason-required", "Say why the step is skipped");
        }
        TenantContext ctx = TenantContext.current();
        store.set(ctx.tenantId(), s.name(), state, note, ctx.userAccountId());
        return progress();
    }

    /** Back to what the data says. */
    @SaasTransactional
    public Progress reopen(String code) {
        Step s = step(code);
        store.clear(TenantContext.current().tenantId(), s.name());
        return progress();
    }

    private Map<String, Long> counts() {
        Map<String, Long> out = new HashMap<>();
        signals.orderedStream().forEach(sig -> {
            try {
                out.putAll(sig.counts());
            } catch (RuntimeException e) {
                // a module's failure leaves its steps to the admin, never breaks the wizard
                log.warn("Onboarding signals of {} failed: {}", sig.getClass().getSimpleName(), e.toString());
            }
        });
        return out;
    }

    /** 100 when a go-live plan is signed off, else the best plan's checklist share; 0 without a plan. */
    private int goLivePercent() {
        GoLiveService g = golive.getIfAvailable();
        if (g == null) {
            return 0;
        }
        try {
            List<PlanView> plans = g.plans();
            if (plans.stream().anyMatch(PlanView::signedOff)) {
                return 100;
            }
            int best = 0;
            for (PlanView p : plans) {
                List<ChecklistItem> items = g.dashboard(p.id()).checklist();
                if (!items.isEmpty()) {
                    int share = (int) (items.stream().filter(ChecklistItem::done).count() * 100 / items.size());
                    best = Math.max(best, Math.min(share, 99));
                }
            }
            return best;
        } catch (RuntimeException e) {
            log.warn("Go-live progress unavailable: {}", e.toString());
            return 0;
        }
    }

    private static Step step(String code) {
        return Arrays.stream(Step.values()).filter(s -> s.name().equals(code)).findFirst()
                .orElseThrow(() -> ApiException.notFound("onboarding step", code));
    }
}
