package vn.yourhrm.recruitment.internal.interview;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Assessments of an application (P-REC-07, BR-REC-038): an internal test or a third-party link, with a deadline, the
 * score against a maximum and a pass mark, the result (PASS / FAIL / INCONCLUSIVE; derived from the pass mark when not
 * given), a result file in Core's document service and the validity of the result. An assignment past its deadline
 * without a result expires (daily job). The result is advisory: it never rejects a candidate by itself (BR-REC-026).
 */
@Service
public class AssessmentService {

    static final Set<String> RESULTS = Set.of("PASS", "FAIL", "INCONCLUSIVE");

    public record AssignCommand(String provider, String assessmentName, String inviteUrl, String externalRef,
            Instant dueAt, BigDecimal maxScore, BigDecimal passMark) {
    }

    public record ResultCommand(BigDecimal score, String result, UUID resultDocumentId, LocalDate expiresOn) {
    }

    /**
     * {@code valid}: completed and not past {@code expiresOn}; {@code reminderSentAt}: when the candidate was reminded
     * of the deadline (D-rec-dev3-08).
     */
    public record AssessmentView(UUID id, UUID applicationId, String provider, String assessmentName,
            String inviteUrl, String externalRef, Instant dueAt, BigDecimal score, BigDecimal maxScore,
            BigDecimal passMark, String result, UUID resultDocumentId, LocalDate expiresOn, String status,
            Instant completedAt, boolean valid, Instant reminderSentAt) {
    }

    /** Candidate message of the deadline reminder (template code {@code ASSESSMENT_REMINDER}, D-rec-dev3-08). */
    public static final String ASSESSMENT_REMINDER = "rec.AssessmentReminder";

    private final RecDb db;
    private final SelectionContexts contexts;
    private final CandidateMessages candidates;
    private final SelectionCatalogues catalogues;
    private final BusinessClock clock;

    AssessmentService(RecDb db, SelectionContexts contexts, CandidateMessages candidates,
            SelectionCatalogues catalogues, BusinessClock clock) {
        this.db = db;
        this.contexts = contexts;
        this.candidates = candidates;
        this.catalogues = catalogues;
        this.clock = clock;
    }

    @RecTransactional
    public AssessmentView assign(UUID applicationId, AssignCommand c) {
        SelectionContext ctx = contexts.require(applicationId, RecruitmentPermissions.ASSESSMENT_MANAGE);
        if (!"ACTIVE".equals(ctx.applicationStatus())) {
            throw ApiException.conflict("application-not-active", "Assessments are assigned to active applications");
        }
        String name = InterviewService.blank(c.assessmentName());
        if (name == null || name.length() > 200) {
            throw ApiException.unprocessable("name-required", "The assessment name is required (at most 200 characters)");
        }
        String provider = c.provider() == null || c.provider().isBlank() ? "INTERNAL"
                : InterviewService.upper(c.provider());
        if (!provider.matches("[A-Z][A-Z0-9_]{1,39}")) {
            throw ApiException.unprocessable("invalid-provider", "The provider is INTERNAL or a connector code");
        }
        String url = InterviewService.blank(c.inviteUrl());
        if (url != null && !url.startsWith("https://")) {
            throw ApiException.unprocessable("invalid-url", "The invitation link must be an https:// link");
        }
        if (!"INTERNAL".equals(provider) && url == null) {
            throw ApiException.unprocessable("invite-url-required", "A third-party assessment needs its link");
        }
        if (c.dueAt() != null && c.dueAt().isBefore(clock.now())) {
            throw ApiException.unprocessable("due-in-past", "The deadline cannot be in the past");
        }
        checkScores(null, c.maxScore(), c.passMark());
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into rec.assessment (tenant_id, id, application_id, provider, assessment_name, invite_url,
                               external_ref, due_at, max_score, pass_mark, created_by, updated_by)
                        values (:t, :id, :a, :p, :n, :url, :ref, :due, :max, :pass, :u, :u)""")
                .param("t", SelectionContexts.tenant()).param("id", id).param("a", applicationId).param("p", provider)
                .param("n", name).param("url", url).param("ref", InterviewService.blank(c.externalRef()))
                .param("due", InterviewService.ts(c.dueAt())).param("max", c.maxScore()).param("pass", c.passMark())
                .param("u", SelectionContexts.currentUser()).update();
        candidates.send(ctx.candidateId(), "rec.AssessmentAssigned", Map.of("assessmentId", id));
        return get(id);
    }

    /** Records the result; without an explicit result, the pass mark decides PASS / FAIL. */
    @RecTransactional
    public AssessmentView recordResult(UUID id, ResultCommand c) {
        AssessmentView a = scoped(id, RecruitmentPermissions.ASSESSMENT_MANAGE);
        if (!Set.of("ASSIGNED", "IN_PROGRESS", "COMPLETED").contains(a.status())) {
            throw ApiException.conflict("assessment-closed", "The assessment is " + a.status());
        }
        checkScores(c.score(), a.maxScore(), a.passMark());
        String result = c.result() == null || c.result().isBlank() ? null : InterviewService.upper(c.result());
        if (result == null) {
            if (c.score() == null || a.passMark() == null) {
                throw ApiException.unprocessable("result-required", "Give the result, or a score with a pass mark");
            }
            result = c.score().compareTo(a.passMark()) >= 0 ? "PASS" : "FAIL";
        } else if (!RESULTS.contains(result)) {
            throw ApiException.unprocessable("invalid-result", "The result is PASS, FAIL or INCONCLUSIVE");
        }
        db.jdbc().sql("""
                        update rec.assessment set score = :score, result = :r, result_document_id = :doc,
                               expires_on = :exp, status = 'COMPLETED', completed_at = coalesce(completed_at, now()),
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("score", c.score()).param("r", result).param("doc", c.resultDocumentId())
                .param("exp", c.expiresOn()).param("u", SelectionContexts.currentUser())
                .param("t", SelectionContexts.tenant()).param("id", id).update();
        return get(id);
    }

    @RecTransactional
    public AssessmentView cancel(UUID id) {
        AssessmentView a = scoped(id, RecruitmentPermissions.ASSESSMENT_MANAGE);
        if (!Set.of("ASSIGNED", "IN_PROGRESS").contains(a.status())) {
            throw ApiException.conflict("assessment-closed", "The assessment is " + a.status());
        }
        db.jdbc().sql("""
                        update rec.assessment set status = 'CANCELLED', updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant()).param("id", id)
                .update();
        return get(id);
    }

    @RecTransactional(readOnly = true)
    public List<AssessmentView> forApplication(UUID applicationId) {
        contexts.require(applicationId, RecruitmentPermissions.ASSESSMENT_VIEW);
        return db.jdbc().sql("select id from rec.assessment where tenant_id = :t and application_id = :a order by created_at")
                .param("t", SelectionContexts.tenant()).param("a", applicationId).query(UUID.class).list().stream()
                .map(this::get).toList();
    }

    @RecTransactional(readOnly = true)
    public AssessmentView view(UUID id) {
        return scoped(id, RecruitmentPermissions.ASSESSMENT_VIEW);
    }

    /** Assignments past their deadline without a result become EXPIRED (daily job); returns how many. */
    @RecTransactional
    public int expire(Instant now) {
        return db.jdbc().sql("""
                        update rec.assessment set status = 'EXPIRED', version = version + 1
                         where tenant_id = :t and status in ('ASSIGNED','IN_PROGRESS') and due_at < :now""")
                .param("t", SelectionContexts.tenant()).param("now", InterviewService.ts(now)).update();
    }

    /**
     * Reminds the candidate of open assessments (ASSIGNED / IN_PROGRESS, active application) whose deadline is less
     * than {@code rec.assessment_reminder_hours} (default 24; 0 = off) away and not yet passed (BR-REC-038,
     * D-rec-dev3-08), through the {@code ASSESSMENT_REMINDER} candidate message. Each assessment is reminded once
     * ({@code reminder_sent_at}). Runs in a tenant context (frequent selection job); returns how many were reminded.
     */
    @RecTransactional
    public int remind(Instant now) {
        record Due(UUID id, UUID applicationId, Instant dueAt) {
        }
        List<Due> open = db.jdbc().sql("""
                        select id, application_id, due_at from rec.assessment
                         where tenant_id = :t and status in ('ASSIGNED','IN_PROGRESS') and reminder_sent_at is null
                           and due_at > :now order by due_at""")
                .param("t", SelectionContexts.tenant()).param("now", InterviewService.ts(now))
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        InterviewService.instant(rs.getTimestamp(3))))
                .list();
        int sent = 0;
        for (Due d : open) {
            SelectionContext ctx = contexts.find(d.applicationId()).orElse(null);
            if (ctx == null || !"ACTIVE".equals(ctx.applicationStatus())) {
                continue;
            }
            int hours = catalogues.assessmentReminderHours(ctx.legalEntityId());
            if (hours <= 0 || now.isBefore(d.dueAt().minus(java.time.Duration.ofHours(hours)))) {
                continue;
            }
            int marked = db.jdbc().sql("""
                            update rec.assessment set reminder_sent_at = :now
                             where tenant_id = :t and id = :id and reminder_sent_at is null""")
                    .param("now", InterviewService.ts(now)).param("t", SelectionContexts.tenant())
                    .param("id", d.id()).update();
            if (marked == 1) {
                candidates.send(ctx.candidateId(), ASSESSMENT_REMINDER, Map.of("assessmentId", d.id(), "dueAt",
                        InterviewService.local(d.dueAt())));
                sent++;
            }
        }
        return sent;
    }

    private AssessmentView scoped(UUID id, String permission) {
        AssessmentView a = get(id);
        SelectionContext ctx = contexts.find(a.applicationId()).orElseThrow();
        if (!contexts.can(permission, ctx)) {
            throw ApiException.notFound("assessment", id);
        }
        return a;
    }

    private AssessmentView get(UUID id) {
        LocalDate today = clock.today();
        return db.jdbc().sql("""
                        select id, application_id, provider, assessment_name, invite_url, external_ref, due_at, score,
                               max_score, pass_mark, result, result_document_id, expires_on, status, completed_at,
                               reminder_sent_at
                          from rec.assessment where tenant_id = :t and id = :id""")
                .param("t", SelectionContexts.tenant()).param("id", id)
                .query((rs, n) -> {
                    LocalDate exp = rs.getObject(13, LocalDate.class);
                    String status = rs.getString(14);
                    return new AssessmentView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                            InterviewService.instant(rs.getTimestamp(7)), rs.getBigDecimal(8), rs.getBigDecimal(9),
                            rs.getBigDecimal(10), rs.getString(11), rs.getObject(12, UUID.class), exp, status,
                            InterviewService.instant(rs.getTimestamp(15)),
                            "COMPLETED".equals(status) && (exp == null || !exp.isBefore(today)),
                            InterviewService.instant(rs.getTimestamp(16)));
                })
                .optional().orElseThrow(() -> ApiException.notFound("assessment", id));
    }

    private static void checkScores(BigDecimal score, BigDecimal max, BigDecimal pass) {
        if (max != null && max.signum() <= 0 || score != null && score.signum() < 0
                || pass != null && pass.signum() < 0) {
            throw ApiException.unprocessable("invalid-score", "Scores are not negative and the maximum is positive");
        }
        if (max != null && (pass != null && pass.compareTo(max) > 0 || score != null && score.compareTo(max) > 0)) {
            throw ApiException.unprocessable("invalid-score", "The score and the pass mark are at most the maximum");
        }
    }
}
