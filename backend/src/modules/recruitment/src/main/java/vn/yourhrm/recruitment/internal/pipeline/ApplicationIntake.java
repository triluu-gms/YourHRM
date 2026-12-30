package vn.yourhrm.recruitment.internal.pipeline;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.candidate.CandidateService;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateInput;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.DuplicateView;
import vn.yourhrm.recruitment.internal.candidate.TalentPoolService;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.pipeline.ScreeningRules.Evaluation;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Application intake (P-REC-04; BR-REC-020/023/026/028): the one entry point for every new application, used by the
 * recruiter screen, Dev1's career-site apply endpoint and job-board / e-mail-inbox imports, and the talent-pool
 * "invite to opening".
 *
 * <p>Contract ({@link #submit}, runs in the caller's Recruitment transaction or its own):
 * <ol>
 *   <li>The opening must exist and be OPEN (422 {@code opening-not-open}).</li>
 *   <li>Candidate: {@code candidateId} when given (must be ACTIVE); otherwise the ACTIVE candidate with the same e-mail
 *       is re-used (one profile per person, BR-REC-020; the profile is not overwritten), and for an internal applicant
 *       ({@code internalEmploymentId}) the profile of the employee's earlier internal application is re-used first
 *       ({@link #internalCandidate}, D-rec-r4-dev1-01); otherwise a new profile is
 *       created from {@code candidate}. A re-used profile (internal or e-mail match) is reported as
 *       {@code candidateReused} (D-rec-r5-dev1-03). Phone / name + birth-date matches are returned as {@code possibleDuplicates}
 *       for a human to merge, never merged here.</li>
 *   <li>One application per candidate and opening, and per internal employee ({@code internalEmploymentId}) and
 *       opening, the latter checked before the candidate is resolved (409 {@code already-applied} with
 *       {@code applicationId} and {@code candidateId}; D-rec-r3-dev1-02).</li>
 *   <li>Screening answers are evaluated against the opening's questions ({@link ScreeningRules}); a knock-out only sets
 *       {@code knockout_flag} (BR-REC-026/028).</li>
 *   <li>The application starts ACTIVE in the pipeline's NEW stage with a {@code stage_history} row.</li>
 * </ol>
 * Consent references (APPLICATION_PROCESSING) are written by the privacy slice (Dev4) around this call; the intake
 * itself does not decide on consent.
 */
@Service
public class ApplicationIntake {

    /**
     * @param candidateId          an existing candidate, or null to find / create from {@code candidate}
     * @param sourceChannel        CAREER_SITE, INTERNAL_BOARD, TOPCV, ..., MANUAL, TALENT_POOL, REFERRAL, OTHER
     * @param jobPostingId         the posting the application came through (optional)
     * @param referralId           the referral (Dev4, optional)
     * @param internalEmploymentId an internal applicant's employment (BR-REC-015/053, optional)
     * @param screeningAnswers     question code → answer
     * @param selfService          the candidate submitted it (career site / import): may state an expected salary
     *                             without the compensation permission
     */
    public record IntakeRequest(UUID candidateId, CandidateInput candidate, UUID openingId, String sourceChannel,
            UUID jobPostingId, UUID referralId, UUID internalEmploymentId, Map<String, Object> screeningAnswers,
            boolean selfService) {
    }

    /**
     * @param candidateCreated a new candidate profile was created from {@code candidate}
     * @param candidateReused  the intake found an existing profile itself, the employee's internal candidate
     *                         ({@link #internalCandidate}) or the ACTIVE candidate with the same e-mail, and used it
     *                         without writing the submitted {@code candidate} data to it (D-rec-r5-dev1-03). False when
     *                         the caller named the profile with {@code candidateId} (it chose that profile; nothing
     *                         it entered was ignored) and when a profile was created.
     */
    public record IntakeResult(UUID candidateId, boolean candidateCreated, boolean candidateReused, UUID applicationId,
            UUID stageId, boolean knockoutFlag, List<String> knockoutCodes, List<DuplicateView> possibleDuplicates) {
    }

    private final RecDb db;
    private final CandidateService candidates;
    private final ApplicationStages stages;
    private final ApplicationVisibility visibility;
    private final TalentPoolService pools;
    private final JsonMapper json;

    public ApplicationIntake(RecDb db, CandidateService candidates, ApplicationStages stages,
            ApplicationVisibility visibility, TalentPoolService pools, JsonMapper json) {
        this.db = db;
        this.pools = pools;
        this.candidates = candidates;
        this.stages = stages;
        this.visibility = visibility;
        this.json = json;
    }

    @RecTransactional
    public IntakeResult submit(IntakeRequest req) {
        String source = req.sourceChannel() == null ? "MANUAL" : req.sourceChannel();
        CandidateService.requireSource(source);
        Map<String, Object> opening = db.jdbc().sql("""
                select id, status, screening_questions::text as questions from rec.job_opening where id = :id""")
                .param("id", req.openingId()).query().listOfRows().stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Job opening", req.openingId()));
        if (!"OPEN".equals(opening.get("status"))) {
            throw ApiException.unprocessable("opening-not-open", "The opening does not accept applications");
        }
        if (req.internalEmploymentId() != null) {
            requireNoInternalApplication(req.internalEmploymentId(), req.openingId());
        }
        UUID candidateId = req.candidateId();
        boolean reused = false;
        if (candidateId == null && req.internalEmploymentId() != null) {
            // D-rec-r4-dev1-01: re-use the profile of the employee's earlier internal application (not overwritten from
            // the request, as with the e-mail match below); an explicit candidateId always wins
            candidateId = internalCandidate(req.internalEmploymentId()).orElse(null);
            reused = candidateId != null;                       // D-rec-r5-dev1-03
        }
        boolean created = false;
        List<DuplicateView> dups = List.of();
        if (candidateId != null) {
            CandidateService.CandidateView c = candidates.get(candidateId);
            if (!"ACTIVE".equals(c.status())) {
                throw ApiException.conflict("candidate-not-active", "The candidate is " + c.status());
            }
        } else {
            if (req.candidate() == null) {
                throw ApiException.unprocessable("candidate-required", "candidateId or candidate data is required");
            }
            Optional<UUID> byEmail = req.candidate().email() == null ? Optional.empty()
                    : candidatesByEmail(req.candidate().email());
            if (byEmail.isPresent()) {
                candidateId = byEmail.get();
                reused = true;                                  // D-rec-r5-dev1-03: the submitted data is not written
            } else {
                CandidateInput in = withSource(req.candidate(), source);
                var r = candidates.create(in, req.selfService() || visibility.compensationVisible());
                candidateId = r.candidate().id();
                created = true;
                dups = r.possibleDuplicates();
            }
        }
        if ("TALENT_POOL".equals(source)) {
            pools.requireConsent(candidateId);      // BR-REC-024: inviting from a pool needs valid pool consent
        }
        Optional<UUID> existing = db.jdbc().sql("""
                select id from rec.application where candidate_id = :c and job_opening_id = :o""")
                .param("c", candidateId).param("o", req.openingId()).query(UUID.class).optional();
        if (existing.isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "already-applied",
                    "The candidate already applied to this opening",
                    Map.of("applicationId", existing.get().toString(), "candidateId", candidateId.toString()));
        }
        List<Map<String, Object>> questions = json.readValue((String) opening.get("questions"),
                new TypeReference<List<Map<String, Object>>>() { });
        Evaluation ev = ScreeningRules.evaluate(questions, req.screeningAnswers());
        UUID id = Ids.newId();
        UUID user = PipelineTemplateService.user();
        db.jdbc().sql("""
                insert into rec.application (tenant_id, id, candidate_id, job_opening_id, job_posting_id, source_channel,
                       referral_id, is_internal, internal_employment_id, knockout_flag, screening_answers, created_by,
                       updated_by)
                values (:t, :id, :c, :o, :p, :src, :ref, :internal, :emp, :ko, cast(:answers as jsonb), :u, :u)""")
                .param("t", PipelineTemplateService.tenant()).param("id", id).param("c", candidateId)
                .param("o", req.openingId()).param("p", req.jobPostingId()).param("src", source)
                .param("ref", req.referralId()).param("internal", req.internalEmploymentId() != null)
                .param("emp", req.internalEmploymentId()).param("ko", ev.knockout())
                .param("answers", json.writeValueAsString(ev.answers())).param("u", user).update();
        ApplicationStages.Moved m = stages.start(id, req.openingId(), user);
        return new IntakeResult(candidateId, created, reused, id, m.toStageId(), ev.knockout(), ev.knockoutCodes(), dups);
    }

    /**
     * D-rec-r3-dev1-02: one application per employee and opening, whatever the channel (internal board, recruiter
     * screen) and whichever candidate profile the earlier application used. Checked before anything is written so the
     * caller gets {@code already-applied} with the existing application instead of the unique index
     * {@code application_internal_employment_uq} failing the insert with a generic {@code data-conflict}.
     */
    private void requireNoInternalApplication(UUID employmentId, UUID openingId) {
        db.jdbc().sql("""
                        select id, candidate_id from rec.application
                         where internal_employment_id = :e and job_opening_id = :o
                         order by applied_at, id limit 1""")
                .param("e", employmentId).param("o", openingId)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .optional().ifPresent(found -> {
                    throw new ApiException(HttpStatus.CONFLICT, "already-applied",
                            "The employee already applied to this opening",
                            Map.of("applicationId", found[0].toString(), "candidateId", found[1].toString()));
                });
    }

    /**
     * The ACTIVE candidate an employee's earlier internal applications use (D-rec-r2-dev1-02, D-rec-r4-dev1-01), shared
     * by the internal board ({@code PipelineCareerIntake}) and the recruiter path of {@link #submit}, so that one
     * employee keeps one profile across openings.
     *
     * <p>Only ACTIVE profiles qualify: an ANONYMISED profile is never re-used (the person then gets a new profile), and
     * a MERGED one no longer carries applications (the merge moved them to the survivor, which is found instead). When
     * the earlier applications point at several ACTIVE profiles (created before the re-use existed, by a recruiter
     * passing another {@code candidateId}, or after a merge was reverted), the profile of the <em>oldest</em>
     * application wins ({@code applied_at}, then id): the choice is stable and does not flip to whichever profile
     * was used last (D-rec-r5-dev1-01).
     */
    public Optional<UUID> internalCandidate(UUID employmentId) {
        return db.jdbc().sql("""
                        select a.candidate_id from rec.application a
                          join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                         where a.internal_employment_id = :e and c.status = 'ACTIVE'
                         order by a.applied_at, a.id limit 1""")
                .param("e", employmentId).query(UUID.class).optional();
    }

    private Optional<UUID> candidatesByEmail(String email) {
        return candidates.findActiveByEmail(email);
    }

    private static CandidateInput withSource(CandidateInput c, String source) {
        return new CandidateInput(c.familyName(), c.middleName(), c.givenName(), c.fullName(), c.birthDate(),
                c.genderCode(), c.nationalityCode(), c.email(), c.phone(), c.address(), c.profile(), c.skills(),
                c.tags(), c.expectedSalaryAmount(), c.expectedSalaryBasis(), c.noticePeriodDays(),
                c.sourceChannel() == null ? source : c.sourceChannel());
    }
}
