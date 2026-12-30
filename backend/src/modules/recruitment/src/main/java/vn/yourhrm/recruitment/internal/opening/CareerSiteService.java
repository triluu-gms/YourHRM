package vn.yourhrm.recruitment.internal.opening;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.core.api.Locations;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.recruitment.internal.privacy.CandidateConsentCapture;
import vn.yourhrm.shared.common.privacy.ConsentRegistry;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.opening.CareerApplicationIntake.Receipt;
import vn.yourhrm.recruitment.internal.opening.CareerApplicationIntake.Submission;
import vn.yourhrm.recruitment.internal.opening.JobBoardConnector.ImportedApplication;
import vn.yourhrm.recruitment.internal.opening.OpeningService.ScreeningQuestion;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.OpeningRow;
import vn.yourhrm.recruitment.internal.opening.OpeningStore.PostingRow;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The tenant career site (BR-REC-014, NFR-REC-002/003) and the internal job board (BR-REC-015), plus the import of
 * job-board applications (BR-REC-017). The career site is rendered by the SSR app, which calls this API with the
 * tenant's service account ({@code rec.career_site.serve}); browsing and applying need no candidate login. Only public
 * data leaves: no requisition, budget or hiring-team data. Applications go through the {@link CareerApplicationIntake}
 * port.
 */
@Service
public class CareerSiteService {

    static final String CAREER_SITE = "CAREER_SITE";
    static final String INTERNAL_BOARD = "INTERNAL_BOARD";

    public record JobSummary(UUID id, String code, String titleVi, String titleEn, UUID orgUnitId,
            String orgUnitName, UUID locationId, String locationName, String jobLevelCode, String employmentType,
            String salaryText, int vacancies, Instant postedAt, Instant validThrough) {
    }

    public record JobDetail(JobSummary job, String jdVi, String jdEn, String requirements,
            List<PublicQuestion> screeningQuestions, Map<String, Object> jsonLd) {
    }

    /** A screening question without its knock-out answer; {@code required} = must be answered (P2C). */
    public record PublicQuestion(String code, String type, String textVi, String textEn, List<String> options,
            boolean required) {
    }

    public record Answer(String code, Object answer) {
    }

    /**
     * {@code consentNoticeVersion}: the version of the APPLICATION_PROCESSING notice shown (required);
     * {@code talentPoolConsent} + {@code talentPoolNoticeVersion}: the optional, separate talent-pool opt-in
     * (BR-REC-024; never pre-ticked, never a condition of applying).
     */
    public record ApplyForm(String familyName, String givenName, String fullName, String email, String phone,
            List<Answer> screeningAnswers, boolean consent, String consentNoticeVersion, String captchaToken,
            Boolean talentPoolConsent, String talentPoolNoticeVersion) {
    }

    /** The consent notices in effect for the apply form (registry text and version), keyed by purpose. */
    public record ConsentNotice(String purpose, int version, String titleVi, String titleEn, String bodyVi,
            String bodyEn) {
    }

    public record InternalApplyForm(UUID employmentId, List<Answer> screeningAnswers) {
    }

    public record Cv(String fileName, byte[] content) {
    }

    public record ApplyResult(UUID applicationId, boolean duplicate) {
    }

    public record ImportResult(int received, int imported, int duplicates) {
    }

    private final OpeningStore store;
    private final CareerApplicationIntake intake;
    private final ApplyGuard guard;
    private final List<JobBoardConnector> connectors;
    private final AuthorizationService authz;
    private final OrgStructureLabels orgLabels;
    private final Locations locations;
    private final LegalEntityProfiles legalEntities;
    private final EmployeeDirectory employees;
    private final JsonMapper json;
    private final Settings settings;
    private final Notifications notifications;
    private final InternalApplicantManager managers;
    private final CandidateConsentCapture consentCapture;

    public CareerSiteService(OpeningStore store, CareerApplicationIntake intake, ApplyGuard guard,
            List<JobBoardConnector> connectors, AuthorizationService authz, OrgStructureLabels orgLabels,
            Locations locations, LegalEntityProfiles legalEntities, EmployeeDirectory employees, JsonMapper json,
            Settings settings, Notifications notifications, InternalApplicantManager managers,
            CandidateConsentCapture consentCapture) {
        this.consentCapture = consentCapture;
        this.settings = settings;
        this.notifications = notifications;
        this.managers = managers;
        this.store = store;
        this.intake = intake;
        this.guard = guard;
        this.connectors = connectors;
        this.authz = authz;
        this.orgLabels = orgLabels;
        this.locations = locations;
        this.legalEntities = legalEntities;
        this.employees = employees;
        this.json = json;
    }

    // ============================================================================================ browse

    @RecTransactional(readOnly = true)
    public List<JobSummary> jobs(boolean internal, String q, UUID locationId, UUID orgUnitId, String jobLevel,
            int limit, int offset) {
        List<OpeningRow> rows = store.published(internal ? INTERNAL_BOARD : CAREER_SITE,
                internal ? List.of("PUBLIC", "INTERNAL") : List.of("PUBLIC"), q == null || q.isBlank() ? null
                        : q.strip(), locationId, orgUnitId, blank(jobLevel), Math.min(Math.max(limit, 1), 200),
                Math.max(offset, 0));
        Map<UUID, OrgStructureLabels.Label> units = orgLabels.orgUnits(
                rows.stream().map(OpeningRow::orgUnitId).filter(Objects::nonNull).collect(Collectors.toSet()),
                OpeningService.today());
        return rows.stream().map(o -> summary(o, live(o.id(), internal ? INTERNAL_BOARD : CAREER_SITE).orElse(null),
                units)).toList();
    }

    @RecTransactional(readOnly = true)
    public JobDetail job(boolean internal, UUID id) {
        String channel = internal ? INTERNAL_BOARD : CAREER_SITE;
        OpeningRow o = publishedOpening(id, channel);
        PostingRow p = live(o.id(), channel).orElseThrow();
        JobSummary s = summary(o, p, orgLabels.orgUnits(o.orgUnitId() == null ? List.of() : List.of(o.orgUnitId()),
                OpeningService.today()));
        List<PublicQuestion> questions = questions(o).stream()
                .map(x -> new PublicQuestion(x.code(), x.type(), x.textVi(), x.textEn(), x.options(),
                        Boolean.TRUE.equals(x.required()))).toList();
        return new JobDetail(s, o.jdVi(), o.jdEn(), o.requirements(), questions, internal ? Map.of() : jsonLd(o, s));
    }

    /** sitemap.xml of the published jobs (NFR-REC-002 SEO); {@code baseUrl} is the tenant's career-site origin. */
    @RecTransactional(readOnly = true)
    public String sitemap(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                """);
        for (OpeningRow o : store.published(CAREER_SITE, List.of("PUBLIC"), null, null, null, null, 5000, 0)) {
            sb.append("  <url><loc>").append(xml(base + "/jobs/" + o.id())).append("</loc>");
            if (o.updatedAt() != null) {
                sb.append("<lastmod>").append(o.updatedAt().toString(), 0, 10).append("</lastmod>");
            }
            sb.append("</url>\n");
        }
        return sb.append("</urlset>\n").toString();
    }

    // ============================================================================================ apply

    /** Career-site application (no candidate login): CAPTCHA, rate limit, consent, CV check, then the intake. */
    @RecTransactional
    public ApplyResult apply(UUID openingId, ApplyForm form, Cv cv) {
        String clientIp = RequestOrigin.optional().map(RequestOrigin::clientIp).orElse(null);
        guard.captcha(form.captchaToken(), clientIp);
        guard.rateLimit(TenantContext.current().tenantId() + "|" + (clientIp != null ? clientIp
                : CandidateCipher.normaliseEmail(form.email())) + "|" + openingId);
        OpeningRow o = publishedOpening(openingId, CAREER_SITE);
        PostingRow p = live(o.id(), CAREER_SITE).orElseThrow();
        if (!form.consent() || blank(form.consentNoticeVersion()) == null) {
            throw ApiException.unprocessable("consent-required",
                    "The applicant must accept the privacy notice before applying");
        }
        if (blank(form.email()) == null && blank(form.phone()) == null) {
            throw ApiException.unprocessable("contact-required", "An e-mail address or a phone number is required");
        }
        if (blank(form.fullName()) == null && blank(form.givenName()) == null) {
            throw ApiException.unprocessable("name-required", "The applicant's name is required");
        }
        String media = ApplyGuard.cvMediaType(cv == null ? null : cv.content());
        Receipt r = intake.submit(new Submission(o.id(), p.id(), CAREER_SITE, blank(form.familyName()),
                blank(form.givenName()), blank(form.fullName()), blank(form.email()), blank(form.phone()),
                answers(form.screeningAnswers()), knockout(o, form.screeningAnswers()),
                form.consentNoticeVersion().strip(), null, cv.fileName(), media, cv.content(), null, Instant.now()));
        consentCapture.give(r.candidateId(), "APPLICATION_PROCESSING", form.consentNoticeVersion(),
                ConsentRegistry.CAREER_SITE);
        if (Boolean.TRUE.equals(form.talentPoolConsent())) {
            consentCapture.give(r.candidateId(), "TALENT_POOL", form.talentPoolNoticeVersion(),
                    ConsentRegistry.CAREER_SITE);
        }
        return new ApplyResult(r.applicationId(), r.duplicate());
    }

    /** The notices the apply form shows (BR-REC-059): empty when the DPO has not published one yet. */
    public List<ConsentNotice> consentNotices() {
        return consentCapture.notices().entrySet().stream().map(e -> new ConsentNotice(e.getKey(),
                e.getValue().version(), e.getValue().titleVi(), e.getValue().titleEn(), e.getValue().bodyVi(),
                e.getValue().bodyEn())).toList();
    }

    /**
     * Internal application from ESS (BR-REC-015): the applicant is identified by their own employment (the
     * {@code rec.internal_board.self} grant has scope SELF, so only the caller's employments are covered). Applying
     * again to the same opening is 409 {@code already-applied} (D-rec-r2-dev1-02); another opening re-uses the
     * employee's candidate profile.
     */
    @RecTransactional
    public ApplyResult applyInternal(UUID openingId, InternalApplyForm form, Cv cv) {
        if (form.employmentId() == null
                || !authz.scopeFor(RecruitmentPermissions.INTERNAL_BOARD_SELF, OpeningService.today())
                        .employmentIds().contains(form.employmentId())) {
            throw ApiException.unprocessable("employment-not-own", "Apply with your own employment");
        }
        OpeningRow o = publishedOpening(openingId, INTERNAL_BOARD);
        PostingRow p = live(o.id(), INTERNAL_BOARD).orElseThrow();
        EmployeeDirectory.EmployeeLabel me = employees.approvalSubject(form.employmentId())
                .orElseThrow(() -> ApiException.unprocessable("employment-not-found", "Your employment is not found"));
        String media = cv == null || cv.content() == null || cv.content().length == 0 ? null
                : ApplyGuard.cvMediaType(cv.content());
        Receipt r = intake.submit(new Submission(o.id(), p.id(), INTERNAL_BOARD, null, null, me.fullName(), null,
                null, answers(form.screeningAnswers()), knockout(o, form.screeningAnswers()), "EMPLOYMENT",
                form.employmentId(), cv == null ? null : cv.fileName(), media, media == null ? null : cv.content(),
                null, Instant.now()));
        if (r.duplicate()) {
            // D-rec-r2-dev1-02: the intake found the employee's application to this opening before writing anything
            throw new ApiException(HttpStatus.CONFLICT, "already-applied", "You already applied to this job",
                    Map.of("applicationId", r.applicationId().toString(), "candidateId", r.candidateId().toString()));
        }
        notifyManager(o, me, r.applicationId());
        return new ApplyResult(r.applicationId(), false);
    }

    /**
     * BR-REC-015, D-rec-dev1-16: tell the applicant's current line manager, when the tenant / legal-entity setting
     * {@code rec.internal_applicant_notify_manager} is on (default on). The text carries the employee number and
     * the job title only (BR-CORE-074); no link into the application, which the manager may not see.
     */
    private void notifyManager(OpeningRow o, EmployeeDirectory.EmployeeLabel me, UUID applicationId) {
        if (!notifyManagerEnabled(o.legalEntityId())) {
            return;
        }
        Optional<UUID> manager = managers.managerOf(me.employmentId(), OpeningService.today());
        if (manager.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("employeeNo", me.employeeNo() == null ? "" : me.employeeNo());
        payload.put("opening", o.titleVi() == null ? o.code() : o.titleVi());
        notifications.send(new Notifications.SendRequest(PlanningCatalogues.INTERNAL_APPLICATION_SUBMITTED, "rec",
                new Notifications.Recipients(null, List.of(Notifications.Audience.employee(manager.get()))), payload,
                "rec.application", applicationId, null,
                // one notice per employee x opening within Core's 24 h de-duplication window
                PlanningCatalogues.INTERNAL_APPLICATION_SUBMITTED + ":" + me.employmentId() + ":" + o.id(), null));
    }

    private boolean notifyManagerEnabled(UUID legalEntityId) {
        Object v;
        try {
            v = settings.value(PlanningCatalogues.SETTING_NOTIFY_INTERNAL_MANAGER,
                    new Settings.Scope(legalEntityId, null), OpeningService.today());
        } catch (RuntimeException e) {
            v = null;
        }
        return v == null ? PlanningCatalogues.NOTIFY_INTERNAL_MANAGER_DEFAULT : Boolean.parseBoolean(v.toString());
    }

    /**
     * BR-REC-017: pulls the board's applications for a published posting into candidates and applications tagged with
     * the board as source. Consent is pending until the candidate confirms (the board's own consent is not ours).
     */
    @RecTransactional
    public ImportResult importFromBoard(UUID postingId) {
        PostingRow p = store.posting(postingId).orElseThrow(() -> ApiException.notFound("Job posting", postingId));
        OpeningRow o = store.opening(p.openingId()).orElseThrow();
        if (!authz.scopeFor(RecruitmentPermissions.POSTING_PUBLISH, OpeningService.today())
                .covers(o.legalEntityId(), o.orgUnitId(), o.location(), null)) {
            throw ApiException.notFound("Job posting", postingId);
        }
        if (!PostingService.BOARDS.contains(p.channel()) || p.externalId() == null) {
            throw ApiException.conflict("posting-not-on-board", "Only a board posting with an external id is imported");
        }
        JobBoardConnector c = connectors.stream().filter(x -> x.channels().contains(p.channel())).findFirst()
                .orElseThrow(() -> ApiException.conflict("no-connector", "No adapter for " + p.channel()));
        List<ImportedApplication> received = c.fetchApplications(TenantContext.current().tenantId(), p.channel(),
                p.externalId(), null);
        int imported = 0;
        int duplicates = 0;
        for (ImportedApplication a : received) {
            String media = a.cvContent() == null ? null : ApplyGuard.sniff(a.cvContent());
            Receipt r = intake.submit(new Submission(o.id(), p.id(), p.channel(), null, null, a.fullName(), a.email(),
                    a.phone(), "[]", false, null, null, a.cvFileName(), media, media == null ? null : a.cvContent(),
                    a.externalApplicationId(), a.appliedAt()));
            if (r.duplicate()) {
                duplicates++;
            } else {
                imported++;
            }
        }
        return new ImportResult(received.size(), imported, duplicates);
    }

    // ============================================================================================ helpers

    private OpeningRow publishedOpening(UUID id, String channel) {
        OpeningRow o = store.opening(id).orElseThrow(() -> ApiException.notFound("Job", id));
        boolean visible = "OPEN".equals(o.status()) && (CAREER_SITE.equals(channel) ? "PUBLIC".equals(o.visibility())
                : List.of("PUBLIC", "INTERNAL").contains(o.visibility()));
        if (!visible || live(o.id(), channel).isEmpty()) {
            throw ApiException.notFound("Job", id);
        }
        return o;
    }

    private Optional<PostingRow> live(UUID openingId, String channel) {
        Instant now = Instant.now();
        return store.postingsOf(openingId).stream().filter(p -> p.channel().equals(channel)
                && "PUBLISHED".equals(p.status()) && (p.expireAt() == null || p.expireAt().isAfter(now))).findFirst();
    }

    private JobSummary summary(OpeningRow o, PostingRow p, Map<UUID, OrgStructureLabels.Label> units) {
        OrgStructureLabels.Label unit = o.orgUnitId() == null ? null : units.get(o.orgUnitId());
        return new JobSummary(o.id(), o.code(), o.titleVi(), o.titleEn(), o.orgUnitId(),
                unit == null ? null : unit.name(), o.location(), locationName(o.location()), o.jobLevelCode(),
                o.employmentType(), PostingService.salaryText(o), o.vacancies(),
                p == null || p.publishAt() == null ? o.openedAt() : p.publishAt(), p == null ? null : p.expireAt());
    }

    private String locationName(UUID locationId) {
        if (locationId == null) {
            return null;
        }
        LocalDate today = OpeningService.today();
        return locations.versions(locationId).stream()
                .filter(v -> !v.validFrom().isAfter(today) && (v.validTo() == null || !v.validTo().isBefore(today)))
                .map(Locations.Version::name).findFirst().orElse(null);
    }

    /** schema.org JobPosting (Google for Jobs) for the SSR page's {@code <script type="application/ld+json">}. */
    private Map<String, Object> jsonLd(OpeningRow o, JobSummary s) {
        Map<String, Object> ld = new LinkedHashMap<>();
        ld.put("@context", "https://schema.org");
        ld.put("@type", "JobPosting");
        ld.put("title", o.titleVi());
        String description = String.join("\n\n", java.util.stream.Stream.of(o.jdVi(), o.requirements())
                .filter(Objects::nonNull).toList());
        ld.put("description", description.isEmpty() ? o.titleVi() : description);
        ld.put("identifier", Map.of("@type", "PropertyValue", "name", "YourHRM", "value", o.code()));
        if (s.postedAt() != null) {
            ld.put("datePosted", s.postedAt().atZone(OpeningService.VN).toLocalDate().toString());
        }
        if (s.validThrough() != null) {
            ld.put("validThrough", s.validThrough().atZone(OpeningService.VN).toOffsetDateTime().toString());
        }
        ld.put("employmentType", o.employmentType());
        ld.put("totalJobOpenings", o.vacancies());
        legalEntities.asOf(o.legalEntityId(), OpeningService.today()).ifPresent(le -> ld.put("hiringOrganization",
                Map.of("@type", "Organization", "name", le.legalNameVi())));
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("@type", "PostalAddress");
        address.put("addressCountry", "VN");
        if (s.locationName() != null) {
            address.put("addressLocality", s.locationName());
        }
        ld.put("jobLocation", Map.of("@type", "Place", "address", address));
        if ("SHOW_RANGE".equals(o.salaryDisplay()) && (o.salaryMin() != null || o.salaryMax() != null)) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("@type", "QuantitativeValue");
            if (o.salaryMin() != null) {
                value.put("minValue", plain(o.salaryMin()));
            }
            if (o.salaryMax() != null) {
                value.put("maxValue", plain(o.salaryMax()));
            }
            value.put("unitText", "MONTH");
            ld.put("baseSalary", Map.of("@type", "MonetaryAmount", "currency",
                    o.currencyCode() == null ? "VND" : o.currencyCode(), "value", value));
        }
        ld.put("directApply", true);
        return ld;
    }

    private List<ScreeningQuestion> questions(OpeningRow o) {
        return json.readValue(o.screeningQuestionsJson(), new TypeReference<List<ScreeningQuestion>>() { });
    }

    /** Advisory knock-out flag (BR-REC-028): an answer equals the question's knock-out answer. */
    private boolean knockout(OpeningRow o, List<Answer> answers) {
        if (answers == null || answers.isEmpty()) {
            return false;
        }
        Map<String, Object> given = new LinkedHashMap<>();
        answers.stream().filter(a -> a.code() != null).forEach(a -> given.put(a.code(), a.answer()));
        return questions(o).stream().anyMatch(q -> q.knockoutAnswer() != null && given.containsKey(q.code())
                && String.valueOf(q.knockoutAnswer()).equalsIgnoreCase(String.valueOf(given.get(q.code()))));
    }

    private String answers(List<Answer> answers) {
        return json.writeValueAsString(answers == null ? List.of() : new ArrayList<>(answers));
    }

    private static BigDecimal plain(BigDecimal v) {
        return v.stripTrailingZeros();
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
