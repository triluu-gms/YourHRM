package vn.yourhrm.people.internal.application.offboarding;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.checklist.ChecklistCatalogues;
import vn.yourhrm.people.internal.application.checklist.ChecklistService;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.ChecklistView;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleDocuments;
import vn.yourhrm.people.internal.application.offboarding.LeaverFacts.Leaver;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Offboarding hand-over of a scheduled separation (BR-PPL-062): the OFFBOARDING checklist with its department
 * clearances (CLEARANCE tasks: IT, Finance, Admin ...), the assets to return, the hand-over minutes, the access
 * revocation date (from the separation, display) and the optional exit interview. "Ready" = every clearance and
 * mandatory task done or waived, no asset PENDING and the hand-over minutes signed.
 */
@Service
public class OffboardingService {

    public static final Set<String> ASSET_CATEGORIES = Set.of("IT_EQUIPMENT", "ACCESS_CARD", "KEY", "UNIFORM",
            "VEHICLE", "DOCUMENT", "TOOL", "OTHER");
    public static final Set<String> ASSET_STATUSES = Set.of("PENDING", "RETURNED", "LOST", "DAMAGED", "WAIVED");
    public static final Set<String> EXIT_REASONS = Set.of("COMPENSATION", "CAREER", "MANAGER", "WORKLOAD",
            "WORK_ENVIRONMENT", "RELOCATION", "PERSONAL", "HEALTH", "STUDY", "OTHER");
    /** Question codes of the exit survey (free answers). */
    public static final List<String> EXIT_QUESTIONS = List.of("REASON_DETAIL", "WHAT_WENT_WELL", "WHAT_TO_IMPROVE",
            "MANAGER_FEEDBACK", "OTHER_COMMENTS");

    public record AssetRequest(String assetCategory, String assetName, String assetTag, Integer quantity,
            String ownerRoleCode, LocalDate returnDueDate, String status, LocalDate returnedOn, String conditionNote,
            BigDecimal valueAmount, Integer version) {
    }

    public record AssetView(UUID id, String assetCategory, String assetName, String assetTag, int quantity,
            String ownerRoleCode, LocalDate returnDueDate, String status, LocalDate returnedOn, String conditionNote,
            BigDecimal valueAmount, String currencyCode, UUID liabilityId, int version) {
    }

    public record HandoverRequest(UUID receiverEmploymentId, LocalDate handoverDate, String workItems, String notes,
            Integer version) {
    }

    public record HandoverView(UUID id, UUID receiverEmploymentId, String receiverName, LocalDate handoverDate,
            String workItems, String notes, UUID documentId, String status, Instant signedAt, int version) {
    }

    public record ExitInterviewRequest(String reasonCategory, Boolean wouldRejoin, Integer satisfactionScore,
            Map<String, String> answers, Boolean declined) {
    }

    /** {@code answers} only with {@code hr.exit_interview.view} (audited) or for the leaver themself. */
    public record ExitInterviewView(UUID id, String status, String channel, String reasonCategory,
            Boolean wouldRejoin, Integer satisfactionScore, Map<String, Object> answers, boolean answersHidden,
            Instant submittedAt, int version) {
    }

    public record Overview(UUID separationId, UUID employmentId, String employeeNo, String employeeName,
            String separationType, String separationStatus, LocalDate lastWorkingDate, LocalDate terminationDate,
            LocalDate accessRevocationDate, ChecklistView checklist, int clearanceOpen, List<AssetView> assets,
            int assetsOutstanding, HandoverView handover, ExitInterviewView exitInterview, boolean ready) {
    }

    private final HrDb db;
    private final HrJson json;
    private final LeaverFacts leavers;
    private final EmployeeAccess access;
    private final AuthorizationService authz;
    private final SensitiveDataAccess sensitive;
    private final ChecklistService checklists;
    private final Documents documents;
    private final Settings settings;
    private final BusinessClock clock;

    public OffboardingService(HrDb db, HrJson json, LeaverFacts leavers, EmployeeAccess access,
            AuthorizationService authz, SensitiveDataAccess sensitive, ChecklistService checklists,
            Documents documents, Settings settings, BusinessClock clock) {
        this.db = db;
        this.json = json;
        this.leavers = leavers;
        this.access = access;
        this.authz = authz;
        this.sensitive = sensitive;
        this.checklists = checklists;
        this.documents = documents;
        this.settings = settings;
        this.clock = clock;
    }

    // ===================================================================================================== overview

    @HrTransactional(readOnly = true)
    public Overview overview(UUID separationId) {
        Leaver l = leavers.of(separationId);
        access.require(PeoplePermissions.OFFBOARDING_VIEW, l.employmentId(), clock.today());
        ChecklistView checklist = checklists.forSeparation(separationId).orElse(null);
        List<AssetView> assets = assets(separationId);
        HandoverView handover = handover(separationId).orElse(null);
        ExitInterviewView exit = exitInterview(separationId, l.employmentId(), false).orElse(null);
        int clearanceOpen = checklist == null ? 0 : checklist.progress().clearanceOpen();
        int outstanding = (int) assets.stream().filter(a -> "PENDING".equals(a.status())).count();
        boolean checklistDone = checklist == null || !"OPEN".equals(checklist.status());
        boolean ready = l.live() && checklistDone && outstanding == 0 && handover != null
                && "SIGNED".equals(handover.status());
        return new Overview(l.separationId(), l.employmentId(), l.employeeNo(), l.fullName(), l.separationType(),
                l.status(), l.lastWorkingDate(), l.terminationDate(), l.accessRevocationDate(), checklist,
                clearanceOpen, assets, outstanding, handover, exit, ready);
    }

    // ===================================================================================================== assets

    @HrTransactional
    public AssetView addAsset(UUID separationId, AssetRequest r) {
        Leaver l = liveLeaver(separationId);
        String category = upper(r.assetCategory());
        if (category == null || !ASSET_CATEGORIES.contains(category)) {
            throw ApiException.unprocessable("invalid-asset-category", "The category is one of " + ASSET_CATEGORIES);
        }
        String name = text(r.assetName(), 200);
        if (name == null) {
            throw ApiException.unprocessable("asset-name-required", "The asset name is required");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.offboarding_asset (tenant_id, id, separation_id, employment_id, asset_category,
                               asset_name, asset_tag, quantity, owner_role_code, return_due_date, value_amount,
                               created_by, updated_by)
                        values (:t, :id, :s, :e, :c, :n, :tag, :q, :o, :due, :v, :u, :u)""")
                .param("t", tenant()).param("id", id).param("s", separationId).param("e", l.employmentId())
                .param("c", category).param("n", name).param("tag", text(r.assetTag(), 100))
                .param("q", r.quantity() == null ? 1 : r.quantity()).param("o", upper(r.ownerRoleCode()))
                .param("due", r.returnDueDate() != null ? r.returnDueDate() : l.lastWorkingDate())
                .param("v", nonNegative(r.valueAmount())).param("u", actor()).update();
        return asset(separationId, id);
    }

    /** Updates an asset: details, or its return (RETURNED / LOST / DAMAGED / WAIVED with the date and condition). */
    @HrTransactional
    public AssetView updateAsset(UUID separationId, UUID assetId, AssetRequest r) {
        Leaver l = liveLeaver(separationId);
        AssetView a = asset(separationId, assetId);
        if (r.version() == null || r.version() != a.version()) {
            throw ApiException.conflict("stale-version", "The asset was changed by someone else; reload it");
        }
        String status = r.status() == null ? a.status() : upper(r.status());
        if (!ASSET_STATUSES.contains(status)) {
            throw ApiException.unprocessable("invalid-asset-status", "The status is one of " + ASSET_STATUSES);
        }
        LocalDate returned = r.returnedOn() != null ? r.returnedOn() : a.returnedOn();
        if (List.of("RETURNED", "DAMAGED").contains(status) && returned == null) {
            returned = clock.today();
        }
        if ("WAIVED".equals(status) && text(r.conditionNote(), 2000) == null && a.conditionNote() == null) {
            throw ApiException.unprocessable("reason-required", "Waiving the return of an asset needs a note");
        }
        String category = r.assetCategory() == null ? a.assetCategory() : upper(r.assetCategory());
        if (!ASSET_CATEGORIES.contains(category)) {
            throw ApiException.unprocessable("invalid-asset-category", "The category is one of " + ASSET_CATEGORIES);
        }
        db.jdbc().sql("""
                        update hr.offboarding_asset
                           set asset_category = :c, asset_name = coalesce(:n, asset_name), asset_tag = coalesce(:tag, asset_tag),
                               quantity = coalesce(:q, quantity), owner_role_code = coalesce(:o, owner_role_code),
                               return_due_date = coalesce(:due, return_due_date), status = :st, returned_on = :ret,
                               condition_note = coalesce(:cn, condition_note), value_amount = coalesce(:v, value_amount),
                               updated_by = :u, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and version = :ver""")
                .param("c", category).param("n", text(r.assetName(), 200)).param("tag", text(r.assetTag(), 100))
                .param("q", r.quantity()).param("o", upper(r.ownerRoleCode())).param("due", r.returnDueDate())
                .param("st", status).param("ret", "PENDING".equals(status) ? null : returned)
                .param("cn", text(r.conditionNote(), 2000)).param("v", nonNegative(r.valueAmount()))
                .param("u", actor()).param("t", tenant()).param("id", assetId).param("ver", r.version()).update();
        return asset(l.separationId(), assetId);
    }

    /** Links a material-liability case opened for a lost / damaged asset (BR-PPL-083). */
    @HrTransactional
    public void linkLiability(UUID assetId, UUID liabilityId) {
        db.jdbc().sql("""
                        update hr.offboarding_asset set liability_id = :l, updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("l", liabilityId).param("u", actor()).param("t", tenant()).param("id", assetId).update();
    }

    // ===================================================================================================== hand-over

    @HrTransactional
    public HandoverView saveHandover(UUID separationId, HandoverRequest r) {
        Leaver l = liveLeaver(separationId);
        if (r.receiverEmploymentId() != null) {
            if (r.receiverEmploymentId().equals(l.employmentId())) {
                throw ApiException.unprocessable("invalid-receiver", "The leaver cannot take over their own work");
            }
            boolean exists = db.jdbc().sql("""
                            select exists (select 1 from hr.employment where tenant_id = :t and id = :e
                               and status in ('ACTIVE','SUSPENDED','PRE_HIRE'))""")
                    .param("t", tenant()).param("e", r.receiverEmploymentId()).query(Boolean.class).single();
            if (!exists) {
                throw ApiException.unprocessable("invalid-receiver", "The receiver is not a current employee");
            }
        }
        Optional<HandoverView> current = handover(separationId);
        if (current.isEmpty()) {
            db.jdbc().sql("""
                            insert into hr.offboarding_handover (tenant_id, id, separation_id, employment_id,
                                   receiver_employment_id, handover_date, work_items, notes, created_by, updated_by)
                            values (:t, :id, :s, :e, :r, :d, :w, :n, :u, :u)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("s", separationId)
                    .param("e", l.employmentId()).param("r", r.receiverEmploymentId()).param("d", r.handoverDate())
                    .param("w", text(r.workItems(), 8000)).param("n", text(r.notes(), 4000)).param("u", actor())
                    .update();
        } else {
            HandoverView h = current.get();
            if (r.version() == null || r.version() != h.version()) {
                throw ApiException.conflict("stale-version", "The hand-over was changed by someone else; reload it");
            }
            if ("SIGNED".equals(h.status())) {
                throw ApiException.conflict("handover-signed", "The signed hand-over minutes cannot be changed");
            }
            db.jdbc().sql("""
                            update hr.offboarding_handover set receiver_employment_id = :r, handover_date = :d,
                                   work_items = :w, notes = :n, updated_by = :u, updated_at = now(),
                                   version = version + 1 where tenant_id = :t and id = :id""")
                    .param("r", r.receiverEmploymentId()).param("d", r.handoverDate())
                    .param("w", text(r.workItems(), 8000)).param("n", text(r.notes(), 4000)).param("u", actor())
                    .param("t", tenant()).param("id", h.id()).update();
        }
        return handover(separationId).orElseThrow();
    }

    /** Uploads the signed hand-over minutes: the hand-over becomes SIGNED. */
    @HrTransactional
    public HandoverView signHandover(UUID separationId, String fileName, String mediaType, byte[] content) {
        Leaver l = liveLeaver(separationId);
        HandoverView h = handover(separationId).orElseThrow(() -> ApiException.unprocessable("handover-missing",
                "Record the hand-over before uploading the signed minutes"));
        if (h.handoverDate() == null) {
            throw ApiException.unprocessable("handover-date-required", "The hand-over date is required to sign");
        }
        DocumentView doc = documents.trustedUpload(new Upload(LifecycleDocuments.DOC_HANDOVER, h.id(),
                l.legalEntityId(), l.personId(), "Biên bản bàn giao " + l.employeeNo(), null, fileName, mediaType,
                content));
        db.jdbc().sql("""
                        update hr.offboarding_handover set document_id = :d, status = 'SIGNED', signed_at = now(),
                               updated_by = :u, updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", doc.id()).param("u", actor()).param("t", tenant()).param("id", h.id()).update();
        return handover(separationId).orElseThrow();
    }

    // ===================================================================================================== exit interview

    /** Invites the leaver to the optional exit interview (idempotent). Called on TerminationScheduled when enabled. */
    @HrTransactional
    public Optional<UUID> invite(UUID separationId, boolean auto) {
        Leaver l = leavers.of(separationId);
        if (!auto) {
            access.require(PeoplePermissions.OFFBOARDING_UPDATE, l.employmentId(), clock.today());
        } else if (!autoInvite(l.legalEntityId())) {
            return Optional.empty();
        }
        if (!l.live()) {
            throw ApiException.conflict("separation-not-live", "The separation is not approved");
        }
        Optional<UUID> existing = db.jdbc().sql("select id from hr.offboarding_exit_interview where tenant_id = :t "
                        + "and separation_id = :s").param("t", tenant()).param("s", separationId)
                .query(UUID.class).optional();
        if (existing.isPresent()) {
            return existing;
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.offboarding_exit_interview (tenant_id, id, separation_id, employment_id, status,
                               created_by, updated_by) values (:t, :id, :s, :e, 'INVITED', :u, :u)""")
                .param("t", tenant()).param("id", id).param("s", separationId).param("e", l.employmentId())
                .param("u", actor()).update();
        return Optional.of(id);
    }

    /** HR records an interview it conducted. */
    @HrTransactional
    public ExitInterviewView recordInterview(UUID separationId, ExitInterviewRequest r) {
        Leaver l = leavers.of(separationId);
        access.require(PeoplePermissions.OFFBOARDING_UPDATE, l.employmentId(), clock.today());
        invite(separationId, false);
        save(separationId, r, "INTERVIEW");
        return exitInterview(separationId, l.employmentId(), false).orElseThrow();
    }

    /** The leaver's own exit survey (ESS), if invited. */
    @HrTransactional(readOnly = true)
    public Optional<ExitInterviewView> myExitInterview() {
        return mySeparation().flatMap(s -> exitInterview(s, null, true));
    }

    @HrTransactional
    public ExitInterviewView submitOwn(ExitInterviewRequest r) {
        UUID separation = mySeparation().orElseThrow(() -> ApiException.notFound("Exit interview", "me"));
        ExitInterviewView v = exitInterview(separation, null, true)
                .orElseThrow(() -> ApiException.notFound("Exit interview", "me"));
        if (!"INVITED".equals(v.status())) {
            throw ApiException.conflict("exit-interview-closed", "The exit interview was already answered");
        }
        save(separation, r, "ESS");
        return exitInterview(separation, null, true).orElseThrow();
    }

    private void save(UUID separationId, ExitInterviewRequest r, String channel) {
        boolean declined = Boolean.TRUE.equals(r.declined());
        String reason = upper(r.reasonCategory());
        if (!declined && reason != null && !EXIT_REASONS.contains(reason)) {
            throw ApiException.unprocessable("invalid-reason", "The reason is one of " + EXIT_REASONS);
        }
        Integer score = r.satisfactionScore();
        if (score != null && (score < 1 || score > 5)) {
            throw ApiException.unprocessable("invalid-score", "The satisfaction score lies between 1 and 5");
        }
        Map<String, String> answers = new LinkedHashMap<>();
        if (!declined && r.answers() != null) {
            for (var e : r.answers().entrySet()) {
                if (!EXIT_QUESTIONS.contains(e.getKey())) {
                    throw ApiException.unprocessable("invalid-question", "Unknown question " + e.getKey());
                }
                String v = text(e.getValue(), 4000);
                if (v != null) {
                    answers.put(e.getKey(), v);
                }
            }
        }
        db.jdbc().sql("""
                        update hr.offboarding_exit_interview
                           set status = :st, channel = :ch, reason_category = :r, would_rejoin = :w,
                               satisfaction_score = :sc, answers = cast(:a as jsonb), conducted_by = :cb,
                               submitted_at = now(), updated_by = :u, updated_at = now(), version = version + 1
                         where tenant_id = :t and separation_id = :s""")
                .param("st", declined ? "DECLINED" : "COMPLETED").param("ch", channel)
                .param("r", declined ? null : reason).param("w", declined ? null : r.wouldRejoin())
                .param("sc", declined ? null : score).param("a", declined ? null : json.write(answers))
                .param("cb", "INTERVIEW".equals(channel) ? actor() : null).param("u", actor())
                .param("t", tenant()).param("s", separationId).update();
    }

    /** The current user's latest live separation (ESS). */
    private Optional<UUID> mySeparation() {
        Set<UUID> mine = authz.scopeFor(PeoplePermissions.ESS_VIEW, clock.today()).employmentIds();
        if (mine.isEmpty()) {
            return Optional.empty();
        }
        return db.jdbc().sql("""
                        select id from hr.separation where tenant_id = :t and employment_id in (:e)
                           and status in ('APPROVED','SCHEDULED','COMPLETED') order by created_at desc limit 1""")
                .param("t", tenant()).param("e", List.copyOf(mine)).query(UUID.class).optional();
    }

    // ===================================================================================================== data

    private Leaver liveLeaver(UUID separationId) {
        Leaver l = leavers.of(separationId);
        access.require(PeoplePermissions.OFFBOARDING_UPDATE, l.employmentId(), clock.today());
        if (!l.live()) {
            throw ApiException.conflict("separation-not-live", "Offboarding applies to an approved separation only");
        }
        return l;
    }

    private boolean autoInvite(UUID legalEntityId) {
        try {
            return settings.booleanValue(ChecklistCatalogues.SETTING_EXIT_INTERVIEW_AUTO,
                    new Settings.Scope(legalEntityId, null), clock.today());
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static final String ASSET_SELECT = """
            select id, asset_category, asset_name, asset_tag, quantity, owner_role_code, return_due_date, status,
                   returned_on, condition_note, value_amount, currency_code, liability_id, version
              from hr.offboarding_asset""";

    public List<AssetView> assets(UUID separationId) {
        return db.jdbc().sql(ASSET_SELECT + " where tenant_id = :t and separation_id = :s order by created_at, id")
                .param("t", tenant()).param("s", separationId).query((rs, n) -> new AssetView(
                        rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                        rs.getString(6), rs.getObject(7, LocalDate.class), rs.getString(8),
                        rs.getObject(9, LocalDate.class), rs.getString(10), rs.getBigDecimal(11), rs.getString(12),
                        rs.getObject(13, UUID.class), rs.getInt(14)))
                .list();
    }

    private AssetView asset(UUID separationId, UUID id) {
        return assets(separationId).stream().filter(a -> a.id().equals(id)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Asset", id));
    }

    private Optional<HandoverView> handover(UUID separationId) {
        return db.jdbc().sql("""
                        select h.id, h.receiver_employment_id, p.full_name, h.handover_date, h.work_items, h.notes,
                               h.document_id, h.status, h.signed_at, h.version
                          from hr.offboarding_handover h
                          left join hr.employment e on e.tenant_id = h.tenant_id and e.id = h.receiver_employment_id
                          left join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where h.tenant_id = :t and h.separation_id = :s""")
                .param("t", tenant()).param("s", separationId)
                .query((rs, n) -> {
                    OffsetDateTime signed = rs.getObject(9, OffsetDateTime.class);
                    return new HandoverView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getObject(4, LocalDate.class), rs.getString(5), rs.getString(6),
                            rs.getObject(7, UUID.class), rs.getString(8), signed == null ? null : signed.toInstant(),
                            rs.getInt(10));
                }).optional();
    }

    /** {@code self}: the leaver's own view; else answers need {@code hr.exit_interview.view} on the employee. */
    private Optional<ExitInterviewView> exitInterview(UUID separationId, UUID employmentId, boolean self) {
        boolean canSee = self || (employmentId != null
                && access.can(PeoplePermissions.EXIT_INTERVIEW_VIEW, employmentId, clock.today()));
        return db.jdbc().sql("""
                        select id, status, channel, reason_category, would_rejoin, satisfaction_score, answers::text,
                               submitted_at, version
                          from hr.offboarding_exit_interview where tenant_id = :t and separation_id = :s""")
                .param("t", tenant()).param("s", separationId)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject(8, OffsetDateTime.class);
                    String answers = rs.getString(7);
                    UUID id = rs.getObject(1, UUID.class);
                    if (canSee && !self && answers != null) {
                        sensitive.recordSensitiveRead(PeoplePermissions.EXIT_INTERVIEW_VIEW,
                                "hr.offboarding_exit_interview", id, null);
                    }
                    return new ExitInterviewView(id, rs.getString(2), rs.getString(3),
                            canSee ? rs.getString(4) : null, canSee ? (Boolean) rs.getObject(5) : null,
                            canSee ? (Integer) rs.getObject(6) : null, canSee ? json.map(answers) : Map.of(),
                            !canSee, at == null ? null : at.toInstant(), rs.getInt(9));
                }).optional();
    }

    private static BigDecimal nonNegative(BigDecimal v) {
        if (v != null && v.signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "The value cannot be negative");
        }
        return v;
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String text(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String v = s.strip();
        if (v.length() > max) {
            throw ApiException.unprocessable("text-too-long", "At most " + max + " characters");
        }
        return v;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
