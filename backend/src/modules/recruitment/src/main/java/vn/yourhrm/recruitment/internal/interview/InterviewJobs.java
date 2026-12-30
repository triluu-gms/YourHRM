package vn.yourhrm.recruitment.internal.interview;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The interview jobs of one tenant (run in its {@code TenantContext}): reminders before a scheduled interview to the
 * panel and the candidate (BR-REC-035, offsets from {@code rec.interview_reminder_offsets_minutes}) and the chasing
 * of overdue scorecards (BR-REC-037: after {@code scorecard_due_at}, again every 24 hours). Both are idempotent: a
 * reminder offset is recorded in {@code reminders_sent}, a chase in {@code last_chased_at}.
 */
@Service
public class InterviewJobs {

    static final Duration CHASE_EVERY = Duration.ofHours(24);

    public record Summary(int reminders, int chases) {
    }

    private final RecDb db;
    private final SelectionContexts contexts;
    private final SelectionCatalogues catalogues;
    private final InterviewService interviews;
    private final Notifications notifications;
    private final CandidateMessages candidates;
    private final JsonMapper json;
    private final TransactionTemplate tx;

    InterviewJobs(RecDb db, SelectionContexts contexts, SelectionCatalogues catalogues, InterviewService interviews,
            Notifications notifications, CandidateMessages candidates, JsonMapper json,
            @Qualifier(RecDb.TX) PlatformTransactionManager tm) {
        this.db = db;
        this.contexts = contexts;
        this.catalogues = catalogues;
        this.interviews = interviews;
        this.notifications = notifications;
        this.candidates = candidates;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
    }

    /** Tenant ids with interviews or offers (platform work, ids only). */
    public List<UUID> tenants() {
        return platform("rec-selection-tenants", () -> db.jdbc().sql("select * from rec.selection_job_tenants()")
                .query(UUID.class).list());
    }

    private <T> T platform(String purpose, Supplier<T> work) {
        try {
            return PlatformContext.call(purpose, () -> tx.execute(s -> work.get()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sends the reminders that are due at {@code now}; returns how many interviews were reminded. */
    @RecTransactional
    public int remind(Instant now) {
        record Due(UUID id, UUID applicationId, int round, Instant start, String sent) {
        }
        // the largest offset of any tenant setting is bounded to 7 days
        List<Due> due = db.jdbc().sql("""
                        select id, application_id, round_no, scheduled_start_at, reminders_sent::text
                          from rec.interview
                         where tenant_id = :t and status = 'SCHEDULED' and scheduled_start_at > :now
                           and scheduled_start_at <= :until order by scheduled_start_at""")
                .param("t", SelectionContexts.tenant()).param("now", InterviewService.ts(now))
                .param("until", InterviewService.ts(now.plus(Duration.ofDays(7))))
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        InterviewService.instant(rs.getTimestamp(4)), rs.getString(5)))
                .list();
        int count = 0;
        Map<UUID, SelectionContext> ctxs = new HashMap<>();
        for (Due d : due) {
            SelectionContext ctx = ctxs.computeIfAbsent(d.applicationId(), a -> contexts.find(a).orElse(null));
            if (ctx == null) {
                continue;
            }
            List<Integer> sent = json.readValue(d.sent(), new TypeReference<List<Integer>>() {
            });
            List<Integer> nowDue = new ArrayList<>();
            for (int offset : catalogues.reminderOffsets(ctx.legalEntityId())) {
                if (offset <= 7 * 24 * 60 && !sent.contains(offset)
                        && !d.start().minus(Duration.ofMinutes(offset)).isAfter(now)) {
                    nowDue.add(offset);
                }
            }
            if (nowDue.isEmpty()) {
                continue;
            }
            List<Integer> all = new ArrayList<>(sent);
            all.addAll(nowDue);
            db.jdbc().sql("update rec.interview set reminders_sent = cast(:s as jsonb) where tenant_id = :t and id = :id")
                    .param("s", json.writeValueAsString(all)).param("t", SelectionContexts.tenant())
                    .param("id", d.id()).update();
            interviews.notifyPanel(d.id(), ctx, d.round(), d.start(), SelectionCatalogues.INTERVIEW_REMINDER);
            candidates.send(ctx.candidateId(), SelectionCatalogues.INTERVIEW_REMINDER, Map.of("interviewId", d.id(),
                    "startsAt", d.start()));
            count++;
        }
        return count;
    }

    /** Chases the evaluators of interviews whose scorecards are overdue at {@code now}; returns the chases sent. */
    @RecTransactional
    public int chase(Instant now) {
        record Overdue(UUID panelId, UUID userId, UUID interviewId, UUID applicationId, int round) {
        }
        List<Overdue> overdue = db.jdbc().sql("""
                        select p.id, p.user_account_id, i.id, i.application_id, i.round_no
                          from rec.interview i
                          join rec.interview_panel p on p.tenant_id = i.tenant_id and p.interview_id = i.id
                         where i.tenant_id = :t and i.status in ('SCHEDULED','COMPLETED')
                           and i.scorecard_due_at < :now and p.panel_role <> 'OBSERVER'
                           and (p.last_chased_at is null or p.last_chased_at <= :again)
                           and not exists (select 1 from rec.scorecard s where s.tenant_id = p.tenant_id
                                              and s.interview_panel_id = p.id and s.status = 'SUBMITTED')
                         order by i.scorecard_due_at""")
                .param("t", SelectionContexts.tenant()).param("now", InterviewService.ts(now))
                .param("again", InterviewService.ts(now.minus(CHASE_EVERY)))
                .query((rs, n) -> new Overdue(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getInt(5)))
                .list();
        Map<UUID, SelectionContext> ctxs = new HashMap<>();
        int count = 0;
        for (Overdue o : overdue) {
            SelectionContext ctx = ctxs.computeIfAbsent(o.applicationId(), a -> contexts.find(a).orElse(null));
            if (ctx == null) {
                continue;
            }
            db.jdbc().sql("""
                            update rec.interview_panel set chase_count = chase_count + 1, last_chased_at = :now
                             where tenant_id = :t and id = :id""")
                    .param("now", InterviewService.ts(now)).param("t", SelectionContexts.tenant())
                    .param("id", o.panelId()).update();
            notifications.send(new SendRequest(SelectionCatalogues.SCORECARD_OVERDUE, "rec",
                    new Recipients(Set.of(o.userId()), List.of()),
                    Map.of("opening", ctx.openingTitle(), "round", o.round()), "rec.interview", o.interviewId(),
                    "/recruitment/selection/my-interviews/" + o.interviewId(),
                    SelectionCatalogues.SCORECARD_OVERDUE + ":" + o.panelId() + ":" + now, null));
            count++;
        }
        return count;
    }

    /** Both jobs. */
    public Summary run(Instant now) {
        return new Summary(remind(now), chase(now));
    }
}
