package vn.yourhrm.recruitment.internal.opening;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.internal.candidate.CandidateFileService;
import vn.yourhrm.recruitment.internal.candidate.CandidateService;
import vn.yourhrm.recruitment.internal.candidate.CandidateService.CandidateInput;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationIntake;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationIntake.IntakeRequest;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationIntake.IntakeResult;
import vn.yourhrm.recruitment.internal.privacy.CandidateConsents;

/**
 * The career site, internal board and job-board imports hand their applications to the pipeline's
 * {@link ApplicationIntake} (one candidate per e-mail, NEW stage, screening evaluation), store the CV as a candidate
 * file (Core documents, CV parsing) and leave a PENDING APPLICATION_PROCESSING consent reference for the registry to
 * confirm. A repeat application to the same opening is answered as a duplicate before the intake runs: the intake's
 * 409 would mark the caller's transaction rollback-only. An internal applicant (no e-mail) is recognised by their
 * employment (D-rec-r2-dev1-02): the same employment and opening is a duplicate, another opening re-uses the
 * candidate of the employee's earlier internal application.
 */
@Component
class PipelineCareerIntake implements CareerApplicationIntake {

    /** An import's original time older than this is kept as {@code applied_at}; a live submission uses now. */
    private static final Duration IMPORT_SKEW = Duration.ofMinutes(5);

    private final RecDb db;
    private final ApplicationIntake intake;
    private final CandidateService candidates;
    private final CandidateFileService files;
    private final CandidateConsents consents;
    private final JsonMapper json;

    PipelineCareerIntake(RecDb db, ApplicationIntake intake, CandidateService candidates, CandidateFileService files,
            CandidateConsents consents, JsonMapper json) {
        this.db = db;
        this.intake = intake;
        this.candidates = candidates;
        this.files = files;
        this.consents = consents;
        this.json = json;
    }

    @Override
    public Receipt submit(Submission s) {
        if (s.internalEmploymentId() != null) {
            // D-rec-r2-dev1-02: an internal applicant has no e-mail; the employment identifies them
            Optional<Receipt> again = db.jdbc().sql("""
                            select candidate_id, id from rec.application
                             where internal_employment_id = :e and job_opening_id = :o
                             order by applied_at, id limit 1""")
                    .param("e", s.internalEmploymentId()).param("o", s.openingId())
                    .query((rs, n) -> new Receipt(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), true))
                    .optional();
            if (again.isPresent()) {
                return again.get();
            }
        }
        Optional<UUID> known = s.internalEmploymentId() != null ? internalCandidate(s.internalEmploymentId())
                : s.email() == null ? Optional.empty() : candidates.findActiveByEmail(s.email());
        if (known.isPresent()) {
            Optional<UUID> existing = db.jdbc().sql("""
                            select id from rec.application where candidate_id = :c and job_opening_id = :o""")
                    .param("c", known.get()).param("o", s.openingId()).query(UUID.class).optional();
            if (existing.isPresent()) {
                return new Receipt(known.get(), existing.get(), true);
            }
        }
        CandidateInput in = known.isPresent() ? null : new CandidateInput(s.familyName(), null, s.givenName(),
                fullName(s), null, null, null, s.email(), s.phone(), null, null, null, null, null, null, null,
                s.sourceChannel());
        IntakeResult r = intake.submit(new IntakeRequest(known.orElse(null), in, s.openingId(), s.sourceChannel(),
                s.postingId(), null, s.internalEmploymentId(), answers(s.screeningAnswersJson()), true));
        if (s.appliedAt() != null && s.appliedAt().isBefore(Instant.now().minus(IMPORT_SKEW))) {
            db.jdbc().sql("update rec.application set applied_at = :at where id = :id")
                    .param("at", Timestamp.from(s.appliedAt())).param("id", r.applicationId()).update();
        }
        if (s.cvContent() != null && s.cvContent().length > 0) {
            files.attachIntakeCv(r.candidateId(), s.cvFileName() == null ? "cv" : s.cvFileName(), s.cvMediaType(),
                    s.cvContent());
        }
        if (s.consentNoticeVersion() != null) {
            consents.pending(r.candidateId(), "APPLICATION_PROCESSING");
        }
        return new Receipt(r.candidateId(), r.applicationId(), false);
    }

    /**
     * D-rec-r2-dev1-02: the ACTIVE candidate an employee's earlier internal application created (the oldest one, if an
     * earlier version of the intake created several), so that a second opening re-uses the profile.
     */
    private Optional<UUID> internalCandidate(UUID employmentId) {
        return db.jdbc().sql("""
                        select a.candidate_id from rec.application a
                          join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                         where a.internal_employment_id = :e and c.status = 'ACTIVE'
                         order by a.applied_at, a.id limit 1""")
                .param("e", employmentId).query(UUID.class).optional();
    }

    private static String fullName(Submission s) {
        if (s.fullName() != null && !s.fullName().isBlank()) {
            return s.fullName().strip();
        }
        String joined = String.join(" ", java.util.stream.Stream.of(s.familyName(), s.givenName())
                .filter(x -> x != null && !x.isBlank()).toList());
        return joined.isBlank() ? null : joined;
    }

    /** The career site's {@code [{code, answer}]} as the intake's code → answer map. */
    private Map<String, Object> answers(String answersJson) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (answersJson == null || answersJson.isBlank()) {
            return out;
        }
        for (JsonNode n : json.readTree(answersJson)) {
            if (n.hasNonNull("code")) {
                out.put(n.get("code").asString(), json.treeToValue(n.get("answer"), Object.class));
            }
        }
        return out;
    }
}
