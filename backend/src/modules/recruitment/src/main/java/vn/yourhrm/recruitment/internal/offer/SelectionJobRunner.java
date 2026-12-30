package vn.yourhrm.recruitment.internal.offer;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.interview.AssessmentService;
import vn.yourhrm.recruitment.internal.interview.InterviewJobs;
import vn.yourhrm.recruitment.internal.opening.PostingService;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * The selection slice's scheduled work for every tenant (stand-in for the SaaS job scheduler, as in T&amp;A): the
 * frequent run (interview reminders, overdue scorecard chasing, assessment deadline reminders, BR-REC-035/037/038;
 * automatic retries of refused job-board postings, NFR-REC-007)
 * and the daily run (offer expiry,
 * BR-REC-046; assessment expiry, BR-REC-038). Each tenant runs in its own {@code TenantContext} so RLS confines it;
 * suspended tenants wait (ADR-0011 §6), tenants without the recruitment module are skipped (BR-SAAS-008), and a
 * failing tenant never stops the others.
 */
@Service
public class SelectionJobRunner {

    private static final String ACTOR = "rec-selection-job";
    private static final String MODULE = "module.rec";
    private static final Logger log = LoggerFactory.getLogger(SelectionJobRunner.class);

    private final InterviewJobs interviews;
    private final OfferService offers;
    private final AssessmentService assessments;
    private final EntitlementCheck entitlement;
    private final ObjectProvider<TenantStates> tenantStates;
    private final PostingService postings;

    SelectionJobRunner(InterviewJobs interviews, OfferService offers, AssessmentService assessments,
            EntitlementCheck entitlement, ObjectProvider<TenantStates> tenantStates, PostingService postings) {
        this.postings = postings;
        this.interviews = interviews;
        this.offers = offers;
        this.assessments = assessments;
        this.entitlement = entitlement;
        this.tenantStates = tenantStates;
    }

    /**
     * Interview reminders, scorecard chasing and assessment deadline reminders (D-rec-dev3-08) of every tenant;
     * returns the number of tenants that ran.
     */
    public int runFrequent(Instant now) {
        return eachTenant(tenant -> {
            var s = interviews.run(now);
            int assessmentReminders = assessments.remind(now);
            int postingRetries = postings.retryDue(now);
            if (s.reminders() + s.chases() + assessmentReminders + postingRetries > 0) {
                log.info("Recruitment selection jobs of tenant {}: {}, {} assessment reminder(s), {} posting retry(ies)",
                        tenant, s, assessmentReminders, postingRetries);
            }
        });
    }

    /** Offer and assessment expiry of every tenant; returns the number of tenants that ran. */
    public int runDaily(LocalDate today, Instant now) {
        return eachTenant(tenant -> {
            int expiredOffers = offers.expire(today);
            int expiredAssessments = assessments.expire(now);
            if (expiredOffers + expiredAssessments > 0) {
                log.info("Recruitment expiry of tenant {} on {}: {} offer(s), {} assessment(s)", tenant, today,
                        expiredOffers, expiredAssessments);
            }
        });
    }

    private int eachTenant(Consumer<UUID> work) {
        int ran = 0;
        for (UUID tenant : runnable(interviews.tenants())) {
            try {
                boolean done = TenantContext.callWith(new TenantContext(tenant, null, ACTOR, null, null), () -> {
                    if (!entitlement.isEnabled(MODULE, null)) {
                        return false;
                    }
                    work.accept(tenant);
                    return true;
                });
                ran += done ? 1 : 0;
            } catch (Exception e) {
                log.error("Recruitment selection job of tenant {} failed: {}", tenant, e.toString());
            }
        }
        return ran;
    }

    private List<UUID> runnable(List<UUID> tenants) {
        TenantStates states = tenantStates.getIfAvailable();
        return states == null ? tenants : tenants.stream().filter(t -> states.of(t).mayRunJobs()).toList();
    }
}
