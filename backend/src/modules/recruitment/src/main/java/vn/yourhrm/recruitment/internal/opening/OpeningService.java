package vn.yourhrm.recruitment.internal.opening;

import vn.yourhrm.recruitment.internal.application.HandoffCodes;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Numbering;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.opening.ContentChecker.Finding;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.OpeningRow;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.OpeningValues;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.PostingRow;
import vn.yourhrm.recruitment.internal.requisition.HiringTeamJson;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore.RequisitionRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Job openings (P-REC-03, BR-REC-013, 018, 019). An opening is created from an APPROVED requisition and the vacancies
 * of its live openings never exceed the requisition's (BR-REC-013, checked under a lock of the requisition row).
 * Life cycle DRAFT → OPEN ⇄ ON_HOLD → FILLED / CLOSED / CANCELLED; holding or ending an opening takes its postings
 * down (BR-REC-019), as does the requisition's own hold / close / cancel / fill ({@link RequisitionStatusReaction}).
 */
@Service
public class OpeningService {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Set<String> SALARY_DISPLAY = Set.of("SHOW_RANGE", "NEGOTIABLE", "HIDDEN");
    static final Set<String> VISIBILITY = Set.of("PUBLIC", "INTERNAL", "REFERRAL_ONLY");
    public static final String SEQUENCE = "REC_OPENING";

    /**
     * Screening question (BR-REC-028): knock-out answers are advisory flags only. {@code required}: the intake answers
     * 422 {@code screening-answer-required} without an answer ({@code ScreeningRules}); kept on save (P2C).
     */
    public record ScreeningQuestion(String code, String type, String textVi, String textEn, List<String> options,
            Object knockoutAnswer, Boolean required) {
    }

    public record TeamMember(UUID userAccountId, String role) {
    }

    public record OpeningInput(UUID requisitionId, String titleVi, String titleEn, String jdVi, String jdEn,
            String requirements, Integer vacancies, UUID pipelineTemplateId, String salaryDisplay, String visibility,
            UUID workLocationId, String jobLevelCode, List<ScreeningQuestion> screeningQuestions,
            List<TeamMember> hiringTeam) {
    }

    public record PostingView(UUID id, UUID openingId, String channel, String channelDetail, String externalId,
            String url, String status, Instant publishAt, Instant expireAt, BigDecimal costAmount,
            String currencyCode, int attempts, String lastError, Instant updatedAt, Instant nextRetryAt) {
    }

    public record OpeningView(UUID id, UUID requisitionId, String requisitionCode, String requisitionStatus,
            UUID legalEntityId, UUID orgUnitId, String code, String titleVi, String titleEn, String jdVi, String jdEn,
            String requirements, int vacancies, UUID pipelineTemplateId, String salaryDisplay, String visibility,
            UUID workLocationId, String jobLevelCode, List<ScreeningQuestion> screeningQuestions,
            List<TeamMember> hiringTeam, String status, Instant openedAt, Instant closedAt, int version,
            List<Finding> contentWarnings, List<PostingView> postings) {
    }

    private final OpeningStore store;
    private final RequisitionStore requisitions;
    private final ContentChecker checker;
    private final PostingService postings;
    private final AuthorizationService authz;
    private final Numbering numbering;
    private final AuditLog audit;
    private final JsonMapper json;

    private final HandoffCodes codes;

    public OpeningService(OpeningStore store, RequisitionStore requisitions, ContentChecker checker,
            PostingService postings, AuthorizationService authz, Numbering numbering, AuditLog audit,
            JsonMapper json, HandoffCodes codes) {
        this.codes = codes;
        this.store = store;
        this.requisitions = requisitions;
        this.checker = checker;
        this.postings = postings;
        this.authz = authz;
        this.numbering = numbering;
        this.audit = audit;
        this.json = json;
    }

    static LocalDate today() {
        return LocalDate.now(VN);
    }

    @RecTransactional(readOnly = true)
    public List<OpeningView> list(String status, UUID requisitionId, int limit, int offset) {
        ScopePredicate scope = authz.scopeFor(RecruitmentPermissions.OPENING_VIEW, today());
        return store.list(scope, status, requisitionId, Math.min(Math.max(limit, 1), 500), Math.max(offset, 0))
                .stream().map(o -> view(o, false)).toList();
    }

    @RecTransactional(readOnly = true)
    public OpeningView get(UUID id) {
        return view(visible(id, RecruitmentPermissions.OPENING_VIEW), true);
    }

    @RecTransactional
    public OpeningView create(OpeningInput in) {
        if (in.requisitionId() == null) {
            throw ApiException.unprocessable("requisition-required", "An opening is created from a requisition");
        }
        RequisitionRow r = requisitions.findForUpdate(in.requisitionId())
                .orElseThrow(() -> ApiException.notFound("Requisition", in.requisitionId()));
        if (!authz.scopeFor(RecruitmentPermissions.OPENING_UPDATE, today())
                .covers(r.legalEntityId(), r.orgUnitId(), r.workLocationId(), null)) {
            throw ApiException.notFound("Requisition", in.requisitionId());
        }
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("requisition-not-approved",
                    "Openings are created from an approved requisition (" + r.status() + ")");
        }
        int left = r.vacancies() - store.vacanciesUsed(r.id(), null);
        OpeningValues v = resolve(in, null, r, Math.max(left, 1));
        checkVacancies(r, v.vacancies(), null);
        UUID id = store.insertOpening(r.id(), nextCode(r.legalEntityId()), v);
        return get(id);
    }

    @RecTransactional
    public OpeningView update(UUID id, OpeningInput in) {
        OpeningRow o = forUpdate(id);
        if (!Set.of("DRAFT", "OPEN", "ON_HOLD").contains(o.status())) {
            throw ApiException.conflict("opening-final", "Opening " + o.code() + " is " + o.status());
        }
        RequisitionRow r = requisitions.findForUpdate(o.requisitionId()).orElseThrow();
        OpeningValues v = resolve(in, o, r, o.vacancies());
        checkVacancies(r, v.vacancies(), o.id());
        store.updateOpening(id, v);
        return get(id);
    }

    /** BR-REC-018 dry run on the stored texts. */
    @RecTransactional(readOnly = true)
    public List<Finding> contentCheck(UUID id) {
        OpeningRow o = visible(id, RecruitmentPermissions.OPENING_VIEW);
        return checker.check(o.titleVi(), o.titleEn(), o.jdVi(), o.jdEn(), o.requirements(), today());
    }

    @RecTransactional
    public OpeningView open(UUID id) {
        OpeningRow o = forUpdate(id);
        if (!Set.of("DRAFT", "ON_HOLD").contains(o.status())) {
            throw ApiException.conflict("opening-not-openable", "Opening " + o.code() + " is " + o.status());
        }
        if (!"APPROVED".equals(o.requisitionStatus())) {
            throw ApiException.conflict("requisition-not-approved",
                    "The requisition is " + o.requisitionStatus() + ": the opening cannot be opened");
        }
        store.setOpeningStatus(id, "OPEN");
        return get(id);
    }

    @RecTransactional
    public OpeningView hold(UUID id) {
        OpeningRow o = forUpdate(id);
        if (!"OPEN".equals(o.status())) {
            throw ApiException.conflict("opening-not-open", "Opening " + o.code() + " is " + o.status());
        }
        store.setOpeningStatus(id, "ON_HOLD");
        postings.takeDown(id, "Opening on hold");
        return get(id);
    }

    /** Ends an opening: CLOSED, FILLED or CANCELLED; its postings come down. */
    @RecTransactional
    public OpeningView end(UUID id, String status, String reason) {
        String s = status == null ? "CLOSED" : status.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("CLOSED", "FILLED", "CANCELLED").contains(s)) {
            throw ApiException.unprocessable("invalid-status", "An opening ends as CLOSED, FILLED or CANCELLED");
        }
        OpeningRow o = forUpdate(id);
        if (!Set.of("DRAFT", "OPEN", "ON_HOLD").contains(o.status())) {
            throw ApiException.conflict("opening-final", "Opening " + o.code() + " is " + o.status());
        }
        store.setOpeningStatus(id, s);
        postings.takeDown(id, "Opening " + s.toLowerCase(Locale.ROOT));
        audit.record(new BusinessAction(s.equals("CANCELLED") ? "CANCEL" : "CLOSE", "rec", "job_opening", id,
                o.legalEntityId(), reason == null ? Map.of("code", o.code())
                        : Map.of("code", o.code(), "reason", reason)));
        return get(id);
    }

    // ============================================================================================ helpers

    private void checkVacancies(RequisitionRow r, int vacancies, UUID except) {
        int used = store.vacanciesUsed(r.id(), except);
        if (used + vacancies > r.vacancies()) {
            throw ApiException.unprocessable("opening-vacancies-exceed-requisition",
                    "Openings of requisition " + r.code() + " would have " + (used + vacancies)
                            + " vacancies; the requisition has " + r.vacancies(),
                    Map.of("requisitionVacancies", r.vacancies(), "alreadyInOpenings", used));
        }
    }

    private OpeningValues resolve(OpeningInput in, OpeningRow cur, RequisitionRow r, int defaultVacancies) {
        String titleVi = pick(blank(in.titleVi()), cur == null ? null : cur.titleVi());
        if (titleVi == null) {
            throw ApiException.unprocessable("title-required", "The Vietnamese title is required");
        }
        int vacancies = in.vacancies() != null ? in.vacancies() : defaultVacancies;
        if (vacancies < 1) {
            throw ApiException.unprocessable("invalid-vacancies", "An opening has at least one vacancy");
        }
        String sd = upper(pick(in.salaryDisplay(), cur == null ? "NEGOTIABLE" : cur.salaryDisplay()));
        if (!SALARY_DISPLAY.contains(sd)) {
            throw ApiException.unprocessable("invalid-salary-display", "Salary display is SHOW_RANGE, NEGOTIABLE or HIDDEN");
        }
        String vis = upper(pick(in.visibility(), cur == null ? "PUBLIC" : cur.visibility()));
        if (!VISIBILITY.contains(vis)) {
            throw ApiException.unprocessable("invalid-visibility", "Visibility is PUBLIC, INTERNAL or REFERRAL_ONLY");
        }
        String questions = in.screeningQuestions() != null ? json.writeValueAsString(in.screeningQuestions())
                : cur == null ? "[]" : cur.screeningQuestionsJson();
        HiringTeamJson.validate(in.hiringTeam(), TeamMember::role);
        String team = in.hiringTeam() != null ? writeTeam(in.hiringTeam())
                : cur == null ? writeTeam(defaultTeam(r)) : cur.hiringTeamJson();
        return new OpeningValues(titleVi, pick(blank(in.titleEn()), cur == null ? null : cur.titleEn()),
                pick(blank(in.jdVi()), cur == null ? r.jdText() : cur.jdVi()),
                pick(blank(in.jdEn()), cur == null ? null : cur.jdEn()),
                pick(blank(in.requirements()), cur == null ? null : cur.requirements()), vacancies,
                pick(in.pipelineTemplateId(), cur == null ? null : cur.pipelineTemplateId()), sd, vis,
                pick(in.workLocationId(), cur == null ? r.workLocationId() : cur.workLocationId()),
                pick(codes.jobLevel("jobLevelCode", blank(in.jobLevelCode())), cur == null ? null : cur.jobLevelCode()),
                questions, team); // PPL-P2C-12: job level against Core's catalogue at entry
    }

    /** The requisition's hiring team carries over to its openings. */
    private List<TeamMember> defaultTeam(RequisitionRow r) {
        return HiringTeamJson.read(json, r.hiringTeamJson(), TeamMember::new);
    }

    private String writeTeam(List<TeamMember> team) {
        return HiringTeamJson.write(json, team, TeamMember::userAccountId, TeamMember::role);
    }

    private String nextCode(UUID le) {
        try {
            return numbering.next(SEQUENCE, le, today());
        } catch (RuntimeException e) {
            return "JOB-" + today().getYear() + "-" + Ids.newId().toString().substring(24).toUpperCase(Locale.ROOT);
        }
    }

    OpeningRow visible(UUID id, String permission) {
        OpeningRow o = store.opening(id).orElseThrow(() -> ApiException.notFound("Job opening", id));
        if (!covers(permission, o)) {
            throw ApiException.notFound("Job opening", id);
        }
        return o;
    }

    private OpeningRow forUpdate(UUID id) {
        OpeningRow o = store.openingForUpdate(id).orElseThrow(() -> ApiException.notFound("Job opening", id));
        if (!covers(RecruitmentPermissions.OPENING_UPDATE, o)) {
            throw ApiException.notFound("Job opening", id);
        }
        return o;
    }

    private boolean covers(String permission, OpeningRow o) {
        return authz.scopeFor(permission, today()).covers(o.legalEntityId(), o.orgUnitId(), o.location(), null);
    }

    OpeningView view(OpeningRow o, boolean detail) {
        List<PostingView> ps = detail ? store.postingsOf(o.id()).stream().map(OpeningService::posting).toList()
                : List.of();
        List<Finding> warnings = detail
                ? checker.check(o.titleVi(), o.titleEn(), o.jdVi(), o.jdEn(), o.requirements(), today()) : List.of();
        return new OpeningView(o.id(), o.requisitionId(), o.requisitionCode(), o.requisitionStatus(),
                o.legalEntityId(), o.orgUnitId(), o.code(), o.titleVi(), o.titleEn(), o.jdVi(), o.jdEn(),
                o.requirements(), o.vacancies(), o.pipelineTemplateId(), o.salaryDisplay(), o.visibility(),
                o.workLocationId(), o.jobLevelCode(),
                json.readValue(o.screeningQuestionsJson(), new TypeReference<List<ScreeningQuestion>>() { }),
                HiringTeamJson.read(json, o.hiringTeamJson(), TeamMember::new), o.status(),
                o.openedAt(), o.closedAt(), o.version(), warnings, ps);
    }

    static PostingView posting(PostingRow p) {
        return new PostingView(p.id(), p.openingId(), p.channel(), p.channelDetail(), p.externalId(), p.url(),
                p.status(), p.publishAt(), p.expireAt(), p.costAmount(), p.currencyCode(), p.attempts(),
                p.lastError(), p.updatedAt(), p.nextRetryAt());
    }

    private static <T> T pick(T v, T fallback) {
        return v != null ? v : fallback;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String upper(String s) {
        return s == null ? null : s.strip().toUpperCase(Locale.ROOT);
    }
}
