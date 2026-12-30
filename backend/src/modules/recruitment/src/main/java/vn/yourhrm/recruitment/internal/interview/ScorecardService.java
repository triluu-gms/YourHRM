package vn.yourhrm.recruitment.internal.interview;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.InterviewService.Row;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Interview scorecards (BR-REC-036): each LEAD / INTERVIEWER of the panel fills in their own scorecard (criteria rated
 * 1-5, an overall recommendation STRONG_NO .. STRONG_YES, a comment) and submits it independently. A submitted
 * scorecard is final. When scorecards are blind (setting {@code rec.scorecard_blind}, default true) a panelist sees
 * the others' submitted scorecards only after submitting their own; holders of {@code rec.scorecard.view} on the
 * requisition's org unit (recruiters, HR) see every submitted scorecard. Drafts are visible to their author only. The
 * recommendation is advisory: no decision is taken from it (BR-REC-026).
 */
@Service
public class ScorecardService {

    static final Set<String> RECOMMENDATIONS = Set.of("STRONG_NO", "NO", "MIXED", "YES", "STRONG_YES");
    private static final int MAX_CRITERIA = 30;
    private static final int MAX_TEXT = 4000;

    public record Rating(String criterion, Integer rating, String note) {
    }

    public record ScorecardInput(List<Rating> ratings, String overallRecommendation, String comment) {
    }

    /** {@code mine}: the caller's own scorecard. */
    public record ScorecardView(UUID id, UUID interviewId, UUID panelId, UUID userAccountId, String displayName,
            String panelRole, List<Rating> ratings, String overallRecommendation, String comment, String status,
            Instant submittedAt, boolean mine) {
    }

    /**
     * @param hiddenCount submitted scorecards of other panelists the caller may not see yet (blind)
     * @param pending     evaluators who have not submitted yet (names only)
     */
    public record ScorecardList(List<ScorecardView> scorecards, int hiddenCount, List<String> pending,
            boolean blind) {
    }

    private final RecDb db;
    private final InterviewService interviews;
    private final SelectionContexts contexts;
    private final SelectionCatalogues catalogues;
    private final JsonMapper json;

    ScorecardService(RecDb db, InterviewService interviews, SelectionContexts contexts, SelectionCatalogues catalogues,
            JsonMapper json) {
        this.db = db;
        this.interviews = interviews;
        this.contexts = contexts;
        this.catalogues = catalogues;
        this.json = json;
    }

    record Panelist(UUID id, String role) {
    }

    /** Saves the caller's draft (creating it on first save). */
    @RecTransactional
    public ScorecardView save(UUID interviewId, ScorecardInput in) {
        Row r = interviews.row(interviewId);
        Panelist me = evaluator(r);
        List<Rating> ratings = ratings(in.ratings(), false);
        String reco = recommendation(in.overallRecommendation(), false);
        String comment = text(in.comment());
        String status = currentStatus(me.id());
        if ("SUBMITTED".equals(status)) {
            throw ApiException.conflict("scorecard-submitted", "A submitted scorecard cannot be changed");
        }
        upsert(r.id(), me.id(), ratings, reco, comment, "DRAFT");
        return own(r.id(), me.id());
    }

    /** Submits the caller's scorecard with the given content (BR-REC-036). */
    @RecTransactional
    public ScorecardView submit(UUID interviewId, ScorecardInput in) {
        Row r = interviews.row(interviewId);
        Panelist me = evaluator(r);
        if ("SCHEDULED".equals(r.status()) && r.start() != null && r.start().isAfter(Instant.now())) {
            throw ApiException.conflict("interview-not-started", "A scorecard is submitted after the interview");
        }
        if ("SUBMITTED".equals(currentStatus(me.id()))) {
            throw ApiException.conflict("scorecard-submitted", "The scorecard was already submitted");
        }
        List<Rating> ratings = ratings(in.ratings(), true);
        String reco = recommendation(in.overallRecommendation(), true);
        upsert(r.id(), me.id(), ratings, reco, text(in.comment()), "SUBMITTED");
        return own(r.id(), me.id());
    }

    @RecTransactional(readOnly = true)
    public ScorecardList list(UUID interviewId) {
        Row r = interviews.row(interviewId);
        SelectionContext ctx = contexts.find(r.applicationId())
                .orElseThrow(() -> ApiException.notFound("interview", interviewId));
        boolean reviewer = contexts.can(RecruitmentPermissions.SCORECARD_VIEW, ctx);
        UUID meUser = SelectionContexts.currentUser();
        List<ScorecardView> all = rows(r.id());
        Map<UUID, String> names = interviews.names(panel(r.id()).stream().map(p -> p.user).toList());
        boolean panelist = panel(r.id()).stream().anyMatch(p -> p.user.equals(meUser));
        if (!reviewer && !panelist) {
            throw ApiException.notFound("interview", interviewId);
        }
        boolean blind = catalogues.scorecardsBlind(ctx.legalEntityId());
        boolean ownSubmitted = all.stream().anyMatch(s -> s.userAccountId().equals(meUser)
                && "SUBMITTED".equals(s.status()));
        List<ScorecardView> visible = new ArrayList<>();
        int hidden = 0;
        for (ScorecardView s : all) {
            boolean mine = s.userAccountId().equals(meUser);
            ScorecardView named = withName(s, names.get(s.userAccountId()), mine);
            if (mine) {
                visible.add(named);
            } else if ("SUBMITTED".equals(s.status())) {
                if (reviewer || !blind || ownSubmitted) {
                    visible.add(named);
                } else {
                    hidden++;
                }
            }
        }
        Set<UUID> submitted = new HashSet<>();
        all.stream().filter(s -> "SUBMITTED".equals(s.status())).forEach(s -> submitted.add(s.userAccountId()));
        List<String> pending = panel(r.id()).stream()
                .filter(p -> !"OBSERVER".equals(p.role) && !submitted.contains(p.user))
                .map(p -> names.getOrDefault(p.user, p.user.toString())).toList();
        return new ScorecardList(visible, hidden, pending, blind);
    }

    // ------------------------------------------------------------------------------------------------ internals

    private Panelist evaluator(Row r) {
        Panelist p = db.jdbc().sql("""
                        select id, panel_role from rec.interview_panel
                         where tenant_id = :t and interview_id = :i and user_account_id = :u""")
                .param("t", SelectionContexts.tenant()).param("i", r.id()).param("u", SelectionContexts.currentUser())
                .query((rs, n) -> new Panelist(rs.getObject(1, UUID.class), rs.getString(2))).optional()
                .orElseThrow(() -> ApiException.notFound("interview", r.id()));
        if ("OBSERVER".equals(p.role())) {
            throw ApiException.unprocessable("observer-no-scorecard", "Observers do not submit scorecards");
        }
        if (!Set.of("SCHEDULED", "COMPLETED").contains(r.status())) {
            throw ApiException.conflict("interview-not-held", "Scorecards are for scheduled or held interviews (status "
                    + r.status() + ")");
        }
        return p;
    }

    private String currentStatus(UUID panelId) {
        return db.jdbc().sql("select status from rec.scorecard where tenant_id = :t and interview_panel_id = :p")
                .param("t", SelectionContexts.tenant()).param("p", panelId).query(String.class).optional()
                .orElse(null);
    }

    private void upsert(UUID interviewId, UUID panelId, List<Rating> ratings, String reco, String comment,
            String status) {
        db.jdbc().sql("""
                        insert into rec.scorecard (tenant_id, id, interview_id, interview_panel_id, ratings,
                               overall_recommendation, comment, status, submitted_at, created_by, updated_by)
                        values (:t, :id, :i, :p, cast(:r as jsonb), :reco, :c, :s,
                                case when :s = 'SUBMITTED' then now() end, :u, :u)
                        on conflict (tenant_id, interview_panel_id) do update
                           set ratings = excluded.ratings, overall_recommendation = excluded.overall_recommendation,
                               comment = excluded.comment, status = excluded.status,
                               submitted_at = excluded.submitted_at, updated_by = excluded.updated_by,
                               version = rec.scorecard.version + 1""")
                .param("t", SelectionContexts.tenant()).param("id", Ids.newId()).param("i", interviewId)
                .param("p", panelId).param("r", json.writeValueAsString(ratings)).param("reco", reco)
                .param("c", comment).param("s", status).param("u", SelectionContexts.currentUser()).update();
    }

    private ScorecardView own(UUID interviewId, UUID panelId) {
        ScorecardView v = rows(interviewId).stream().filter(s -> s.panelId().equals(panelId)).findFirst()
                .orElseThrow();
        return withName(v, interviews.names(List.of(v.userAccountId())).get(v.userAccountId()), true);
    }

    private List<ScorecardView> rows(UUID interviewId) {
        return db.jdbc().sql("""
                        select s.id, s.interview_id, s.interview_panel_id, p.user_account_id, p.panel_role,
                               s.ratings::text, s.overall_recommendation, s.comment, s.status, s.submitted_at
                          from rec.scorecard s
                          join rec.interview_panel p on p.tenant_id = s.tenant_id and p.id = s.interview_panel_id
                         where s.tenant_id = :t and s.interview_id = :i order by s.submitted_at nulls last, s.id""")
                .param("t", SelectionContexts.tenant()).param("i", interviewId)
                .query((rs, n) -> new ScorecardView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), null, rs.getString(5),
                        json.readValue(rs.getString(6), new TypeReference<List<Rating>>() {
                        }), rs.getString(7), rs.getString(8), rs.getString(9),
                        InterviewService.instant(rs.getTimestamp(10)), false))
                .list();
    }

    private record PanelRow(UUID user, String role) {
    }

    private List<PanelRow> panel(UUID interviewId) {
        return db.jdbc().sql("""
                        select user_account_id, panel_role from rec.interview_panel
                         where tenant_id = :t and interview_id = :i order by created_at, id""")
                .param("t", SelectionContexts.tenant()).param("i", interviewId)
                .query((rs, n) -> new PanelRow(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    private static ScorecardView withName(ScorecardView s, String name, boolean mine) {
        return new ScorecardView(s.id(), s.interviewId(), s.panelId(), s.userAccountId(), name, s.panelRole(),
                s.ratings(), s.overallRecommendation(), s.comment(), s.status(), s.submittedAt(), mine);
    }

    private static List<Rating> ratings(List<Rating> in, boolean required) {
        List<Rating> list = in == null ? List.of() : in;
        if (required && list.isEmpty()) {
            throw ApiException.unprocessable("ratings-required", "Rate at least one criterion");
        }
        if (list.size() > MAX_CRITERIA) {
            throw ApiException.unprocessable("too-many-criteria", "At most " + MAX_CRITERIA + " criteria");
        }
        Set<String> seen = new HashSet<>();
        List<Rating> out = new ArrayList<>();
        for (Rating r : list) {
            String c = r == null ? null : InterviewService.blank(r.criterion());
            if (c == null || !seen.add(c)) {
                throw ApiException.unprocessable("invalid-criterion", "Every rating names a distinct criterion");
            }
            if (r.rating() == null ? required : r.rating() < 1 || r.rating() > 5) {
                throw ApiException.unprocessable("invalid-rating", "Ratings are 1 to 5", Map.of("criterion", c));
            }
            out.add(new Rating(c, r.rating(), text(r.note())));
        }
        return out;
    }

    private static String recommendation(String value, boolean required) {
        String v = InterviewService.blank(value);
        if (v == null) {
            if (required) {
                throw ApiException.unprocessable("recommendation-required", "The overall recommendation is required");
            }
            return null;
        }
        String u = InterviewService.upper(v);
        if (!RECOMMENDATIONS.contains(u)) {
            throw ApiException.unprocessable("invalid-recommendation",
                    "The recommendation is STRONG_NO, NO, MIXED, YES or STRONG_YES");
        }
        return u;
    }

    private static String text(String s) {
        String v = InterviewService.blank(s);
        if (v != null && v.length() > MAX_TEXT) {
            throw ApiException.unprocessable("text-too-long", "At most " + MAX_TEXT + " characters");
        }
        return v;
    }
}
