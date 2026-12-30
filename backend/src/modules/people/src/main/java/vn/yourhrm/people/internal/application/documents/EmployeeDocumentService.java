package vn.yourhrm.people.internal.application.documents;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.DocumentRetention;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.PeopleLegalParameters;
import vn.yourhrm.people.internal.application.family.FamilyCatalogues;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.application.family.SelfServiceScope.Self;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * Employee document repository (BR-PPL-133, NFR-PPL-012, Dev2 ppl-p2) over {@code hr.hr_document}: the files live in
 * Core's document service (versions there), the repository row carries the category, confidentiality, source record
 * and retention. Categories ({@code hr.employee_document_category}) set the retention period and anchor (employment
 * end or upload); statutory categories never go below the legal floor {@code privacy.retention.labour_records_years}.
 * Legal holds ({@code hr.employee_document_hold}) block the purge. The purge marks the rows PURGED and appends to a
 * per-tenant hash chain ({@code hr.employee_document_purge_log}) that can be verified (verifiable deletion).
 *
 * <p>RESTRICTED documents are listed only for users who may manage the person's documents; ESS shows the employee
 * the categories marked visible.
 */
@Service
public class EmployeeDocumentService {

    public record CategoryData(String nameVi, String nameEn, Integer retentionYears, String retentionAnchor,
            Boolean statutory, String confidentiality, Boolean essVisible, String retentionClassCode, Boolean active) {
    }

    /** {@code effectiveRetentionYears}: the category's years raised to the legal floor when statutory. */
    public record CategoryView(UUID id, String code, String nameVi, String nameEn, Integer retentionYears,
            Integer effectiveRetentionYears, String retentionAnchor, boolean statutory, String confidentiality,
            boolean essVisible, String retentionClassCode, boolean active, int version) {
    }

    public record DocumentView(UUID id, UUID personId, UUID employmentId, String categoryCode, UUID documentId,
            String title, String confidentiality, String sourceEntity, UUID sourceId, int versionNo, String status,
            LocalDate retentionAnchorDate, LocalDate retentionUntil, boolean held, Instant createdAt, int version) {
    }

    public record HoldView(UUID id, UUID personId, String categoryCode, String reason, String caseRef, String status,
            Instant placedAt, UUID placedBy, Instant releasedAt, UUID releasedBy, String releaseReason, int version) {
    }

    public record PurgeEntry(long seq, String target, UUID personId, UUID hrDocumentId, UUID documentId,
            String categoryCode, LocalDate retentionUntil, String outcome, String runRef, Instant purgedAt,
            String rowHash) {
    }

    public record PurgeCandidate(UUID hrDocumentId, UUID personId, String categoryCode, LocalDate retentionUntil,
            boolean held) {
    }

    public record PurgeResult(String runRef, int purged, int heldBack, List<UUID> purgedIds) {
    }

    public record ChainCheck(int entries, boolean valid, Long firstBrokenSeq) {
    }

    private record Category(String code, Integer years, String anchor, boolean statutory, String confidentiality,
            boolean essVisible) {
    }

    private static final Object[][] DEFAULTS = {
            {"LABOUR_CONTRACT", "Hợp đồng lao động, phụ lục", "Labour contracts and appendices", null, "EMPLOYMENT_END",
                    true, "CONFIDENTIAL", true},
            {"DECISION", "Quyết định nhân sự", "HR decisions", null, "EMPLOYMENT_END", true, "CONFIDENTIAL", true},
            {DocumentKeys.CATEGORY_ESIGNED, "Văn bản ký điện tử", "E-signed documents", null, "EMPLOYMENT_END", true,
                    "CONFIDENTIAL", true},
            {"IDENTITY", "Giấy tờ tùy thân", "Identity documents", null, "EMPLOYMENT_END", true, "RESTRICTED", false},
            {"EDUCATION", "Bằng cấp, chứng chỉ", "Degrees and certificates", 5, "EMPLOYMENT_END", false,
                    "CONFIDENTIAL", true},
            {"HEALTH", "Giấy khám sức khỏe", "Health certificates", 5, "EMPLOYMENT_END", false, "RESTRICTED", false},
            {DocumentKeys.CATEGORY_LETTER, "Văn bản nhân sự theo yêu cầu", "HR letters", 2, "UPLOAD", false,
                    "CONFIDENTIAL", true},
            {FamilyCatalogues.EVIDENCE_CATEGORY, "Minh chứng người phụ thuộc", "Dependant evidence", null,
                    "EMPLOYMENT_END", true, "CONFIDENTIAL", false},
            {"OTHER", "Khác", "Other", 5, "EMPLOYMENT_END", false, "CONFIDENTIAL", false}};

    private final HrDb db;
    private final PersonSupport support;
    private final SelfServiceScope self;
    private final AuthorizationService authz;
    private final EmployeeAccess access;
    private final Documents documents;
    private final PeopleLegalParameters legal;
    private final AuditLog audit;
    private final ObjectProvider<DocumentRetention> coreRetention;

    public EmployeeDocumentService(HrDb db, PersonSupport support, SelfServiceScope self, AuthorizationService authz,
            EmployeeAccess access,
            Documents documents, PeopleLegalParameters legal, AuditLog audit,
            ObjectProvider<DocumentRetention> coreRetention) {
        this.db = db;
        this.support = support;
        this.self = self;
        this.authz = authz;
        this.access = access;
        this.documents = documents;
        this.legal = legal;
        this.audit = audit;
        this.coreRetention = coreRetention;
    }

    // ============================================================================================= categories

    @HrTransactional
    public List<CategoryView> categories() {
        if (!authz.hasPermission(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW)
                && !authz.hasPermission(PeoplePermissions.DOCUMENT_CATEGORY_MANAGE)) {
            throw DocumentKeys.forbidden("Viewing document categories needs " + PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW);
        }
        ensureDefaults();
        Integer floor = floor();
        return db.jdbc().sql("select * from hr.employee_document_category where tenant_id = :t order by code")
                .param("t", support.tenant()).query((rs, n) -> category(rs, floor)).list();
    }

    /** Creates or changes a category; the retention of its live documents is recomputed. */
    @HrTransactional
    public CategoryView saveCategory(String code, CategoryData d, Integer expectedVersion) {
        if (!authz.hasTenantWidePermission(PeoplePermissions.DOCUMENT_CATEGORY_MANAGE)) {
            throw DocumentKeys.forbidden("Managing document categories needs a tenant-wide "
                    + PeoplePermissions.DOCUMENT_CATEGORY_MANAGE);
        }
        ensureDefaults();
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (!c.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            throw ApiException.unprocessable("invalid-category-code", "Category code: 2-40 of A-Z, 0-9, _");
        }
        if (d.nameVi() == null || d.nameVi().isBlank()) {
            throw ApiException.unprocessable("name-required", "The Vietnamese name is required");
        }
        String anchor = d.retentionAnchor() == null ? "EMPLOYMENT_END" : d.retentionAnchor();
        String conf = d.confidentiality() == null ? "CONFIDENTIAL" : d.confidentiality();
        if (!DocumentKeys.ANCHORS.contains(anchor) || !DocumentKeys.CONFIDENTIALITY.contains(conf)) {
            throw ApiException.unprocessable("invalid-category", "Anchor " + DocumentKeys.ANCHORS
                    + ", confidentiality " + DocumentKeys.CONFIDENTIALITY);
        }
        if (d.retentionYears() != null && (d.retentionYears() < 0 || d.retentionYears() > 100)) {
            throw ApiException.unprocessable("invalid-retention", "Retention is 0-100 years");
        }
        UUID t = support.tenant();
        Optional<CategoryView> existing = findCategory(c);
        if (existing.isPresent()) {
            if (expectedVersion != null && existing.get().version() != expectedVersion) {
                throw ApiException.conflict("stale-version", "Category " + c + " was changed; reload and retry");
            }
            db.jdbc().sql("""
                            update hr.employee_document_category set name_vi = :vi, name_en = :en, retention_years = :y,
                                   retention_anchor = :an, statutory = :st, confidentiality = :cf, ess_visible = :ess,
                                   retention_class_code = :rc, active = :act, version = version + 1, updated_by = :a
                             where tenant_id = :t and code = :c""")
                    .param("vi", d.nameVi().strip()).param("en", d.nameEn()).param("y", d.retentionYears())
                    .param("an", anchor).param("st", Boolean.TRUE.equals(d.statutory())).param("cf", conf)
                    .param("ess", Boolean.TRUE.equals(d.essVisible())).param("rc", d.retentionClassCode())
                    .param("act", d.active() == null || d.active()).param("a", support.actor()).param("t", t)
                    .param("c", c).update();
        } else {
            db.jdbc().sql("""
                            insert into hr.employee_document_category (tenant_id, code, name_vi, name_en, retention_years,
                                   retention_anchor, statutory, confidentiality, ess_visible, retention_class_code,
                                   active, created_by, updated_by)
                            values (:t, :c, :vi, :en, :y, :an, :st, :cf, :ess, :rc, :act, :a, :a)""")
                    .param("t", t).param("c", c).param("vi", d.nameVi().strip()).param("en", d.nameEn())
                    .param("y", d.retentionYears()).param("an", anchor).param("st", Boolean.TRUE.equals(d.statutory()))
                    .param("cf", conf).param("ess", Boolean.TRUE.equals(d.essVisible()))
                    .param("rc", d.retentionClassCode()).param("act", d.active() == null || d.active())
                    .param("a", support.actor()).update();
        }
        // a changed period applies to the documents already filed
        db.jdbc().sql("""
                        update hr.hr_document set retention_until = null, updated_at = now()
                         where tenant_id = :t and category_code = :c and status = 'ACTIVE'""")
                .param("t", t).param("c", c).update();
        computeRetention(support.today());
        audit.record(new BusinessAction("SAVE_DOCUMENT_CATEGORY", "hr", "employee_document_category",
                findCategory(c).orElseThrow().id(), null, Map.of("code", c, "retentionYears",
                        String.valueOf(d.retentionYears()), "statutory", String.valueOf(d.statutory()))));
        return findCategory(c).orElseThrow();
    }

    // ============================================================================================= repository

    /** The person's documents (all statuses), newest first; RESTRICTED ones only for managers of the person. */
    @HrTransactional
    public List<DocumentView> list(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW, personId);
        ensureDefaults();
        boolean restricted = canManage(personId);
        return query("d.person_id = :p" + (restricted ? "" : " and d.confidentiality <> 'RESTRICTED'"),
                Map.of("p", personId));
    }

    @HrTransactional
    public DocumentView upload(UUID personId, UUID employmentId, String categoryCode, String title, String fileName,
            String mediaType, byte[] content) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE, personId);
        Category cat = requireCategory(categoryCode);
        if (employmentId != null) {
            requireEmploymentOf(personId, employmentId);
        }
        Documents.DocumentView doc = documents.upload(new Documents.Upload(DocumentKeys.DOC_EMPLOYEE, personId, null,
                personId, title == null || title.isBlank() ? fileName : title.strip(), cat.confidentiality(), fileName,
                mediaType, content));
        UUID id = insert(personId, employmentId, cat, doc.id(), title == null || title.isBlank() ? fileName
                : title.strip(), null, null);
        audit.record(new BusinessAction("FILE_EMPLOYEE_DOCUMENT", "hr", "hr_document", id, null,
                Map.of("category", cat.code(), "documentId", doc.id().toString())));
        return require(id);
    }

    /** A new file version of a filed document (Core keeps the previous versions). */
    @HrTransactional
    public DocumentView addVersion(UUID id, int expectedVersion, String fileName, String mediaType, byte[] content) {
        DocumentView d = require(id);
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE, d.personId());
        if (!"ACTIVE".equals(d.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "The document is " + d.status());
        }
        if (d.version() != expectedVersion) {
            throw ApiException.conflict("stale-version", "The document was changed; reload and retry");
        }
        Documents.DocumentView doc = documents.addVersion(d.documentId(), fileName, mediaType, content);
        db.jdbc().sql("""
                        update hr.hr_document set version_no = :vn, version = version + 1, updated_by = :a, updated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("vn", doc.currentVersionNo()).param("a", support.actor()).param("t", support.tenant())
                .param("id", id).update();
        return require(id);
    }

    /** Withdraws a document filed by mistake (kept for audit; the retention purge still removes it). */
    @HrTransactional
    public DocumentView withdraw(UUID id, int expectedVersion) {
        DocumentView d = require(id);
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE, d.personId());
        int n = db.jdbc().sql("""
                        update hr.hr_document set status = 'WITHDRAWN', version = version + 1, updated_by = :a,
                               updated_at = now()
                         where tenant_id = :t and id = :id and version = :v and status = 'ACTIVE'""")
                .param("a", support.actor()).param("t", support.tenant()).param("id", id).param("v", expectedVersion)
                .update();
        if (n == 0) {
            throw ApiException.conflict("stale-version", "The document was changed or is not active; reload and retry");
        }
        audit.record(new BusinessAction("WITHDRAW_EMPLOYEE_DOCUMENT", "hr", "hr_document", id, null, Map.of()));
        return require(id);
    }

    /** A short-lived link to a file version (null = current); confidential and restricted downloads are audited. */
    @HrTransactional
    public Documents.DownloadLink link(UUID id, Integer fileVersion) {
        DocumentView d = require(id);
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW, d.personId());
        if ("RESTRICTED".equals(d.confidentiality()) && !canManage(d.personId())) {
            throw ApiException.notFound("Employee document", id);
        }
        if ("PURGED".equals(d.status())) {
            throw ApiException.unprocessable("document-purged", "The document was purged at the end of its retention");
        }
        Documents.DownloadLink link = documents.trustedLink(d.documentId(), fileVersion);
        if (!"INTERNAL".equals(d.confidentiality())) {
            audit.record(new BusinessAction("DOWNLOAD_EMPLOYEE_DOCUMENT", "hr", "hr_document", id, null,
                    Map.of("confidentiality", d.confidentiality(), "fileVersion", String.valueOf(fileVersion))));
        }
        return link;
    }

    // ============================================================================================= ESS

    @HrTransactional
    public List<DocumentView> mine() {
        Self me = self.require(PeoplePermissions.ESS_VIEW);
        ensureDefaults();
        return query("""
                d.person_id = :p and d.status = 'ACTIVE' and d.confidentiality <> 'RESTRICTED'
                and exists (select 1 from hr.employee_document_category c where c.tenant_id = d.tenant_id
                               and c.code = d.category_code and c.ess_visible)""", Map.of("p", me.personId()));
    }

    @HrTransactional(readOnly = true)
    public Documents.DownloadLink myLink(UUID id) {
        Self me = self.require(PeoplePermissions.ESS_VIEW);
        DocumentView d = mineOne(me, id);
        return documents.trustedLink(d.documentId(), null);
    }

    private DocumentView mineOne(Self me, UUID id) {
        return query("""
                d.id = :id and d.person_id = :p and d.status = 'ACTIVE' and d.confidentiality <> 'RESTRICTED'
                and exists (select 1 from hr.employee_document_category c where c.tenant_id = d.tenant_id
                               and c.code = d.category_code and c.ess_visible)""",
                Map.of("id", id, "p", me.personId())).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Employee document", id));
    }

    // ============================================================================================= other streams

    /**
     * Files a document produced by another People flow (signed e-contract, issued letter) without a user check: the
     * calling flow authorised its action. Returns the repository row id.
     */
    @HrTransactional
    public UUID fileTrusted(UUID personId, UUID employmentId, String categoryCode, UUID documentId, String title,
            String sourceEntity, UUID sourceId) {
        ensureDefaults();
        Category cat = requireCategory(categoryCode);
        return insert(personId, employmentId, cat, documentId, title, sourceEntity, sourceId);
    }

    // ============================================================================================= legal hold

    @HrTransactional(readOnly = true)
    public List<HoldView> holds(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_DOCUMENT_VIEW, personId);
        return db.jdbc().sql("""
                        select * from hr.employee_document_hold where tenant_id = :t and person_id = :p
                         order by placed_at desc""")
                .param("t", support.tenant()).param("p", personId).query(this::hold).list();
    }

    @HrTransactional
    public HoldView placeHold(UUID personId, String categoryCode, String reason, String caseRef) {
        support.requirePerson(PeoplePermissions.LEGAL_HOLD_MANAGE, personId);
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A legal hold needs a reason");
        }
        String cat = categoryCode == null || categoryCode.isBlank() ? null : requireCategory(categoryCode).code();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.employee_document_hold (tenant_id, id, person_id, category_code, reason, case_ref,
                               placed_by, created_by, updated_by)
                        values (:t, :id, :p, :c, :r, :ref, :a, :a, :a)""")
                .param("t", support.tenant()).param("id", id).param("p", personId).param("c", cat)
                .param("r", reason.strip()).param("ref", caseRef).param("a", support.actor()).update();
        audit.record(new BusinessAction("PLACE_LEGAL_HOLD", "hr", "person", personId, null,
                Map.of("holdId", id.toString(), "category", String.valueOf(cat))));
        return requireHold(id);
    }

    @HrTransactional
    public HoldView releaseHold(UUID holdId, String reason) {
        HoldView h = requireHold(holdId);
        support.requirePerson(PeoplePermissions.LEGAL_HOLD_MANAGE, h.personId());
        if (!"ACTIVE".equals(h.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "The hold is already released");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Releasing a legal hold needs a reason");
        }
        db.jdbc().sql("""
                        update hr.employee_document_hold set status = 'RELEASED', released_at = now(), released_by = :a,
                               release_reason = :r, version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id""")
                .param("a", support.actor()).param("r", reason.strip()).param("t", support.tenant())
                .param("id", holdId).update();
        audit.record(new BusinessAction("RELEASE_LEGAL_HOLD", "hr", "person", h.personId(), null,
                Map.of("holdId", holdId.toString())));
        return requireHold(holdId);
    }

    /** True when an ACTIVE hold covers all of the person's data (no category). */
    public boolean personHeld(UUID personId) {
        return Boolean.TRUE.equals(db.jdbc().sql("""
                        select exists (select 1 from hr.employee_document_hold where tenant_id = :t and person_id = :p
                                         and status = 'ACTIVE' and category_code is null)""")
                .param("t", support.tenant()).param("p", personId).query(Boolean.class).single());
    }

    // ============================================================================================= retention

    /**
     * Sets the retention end of live documents that have none yet: anchor = upload date, or the end of the person's
     * last employment once no employment is live; end = anchor + the category's effective years. Returns the number
     * of rows set. Runs daily and after a category change.
     */
    @HrTransactional
    public int computeRetention(LocalDate today) {
        UUID t = support.tenant();
        Integer floor = floor();
        var rows = db.jdbc().sql("""
                        select d.id, d.person_id, c.retention_years, c.retention_anchor, c.statutory,
                               c.retention_class_code, d.created_at::date as uploaded,
                               (select max(e.end_date) from hr.employment e where e.tenant_id = d.tenant_id
                                   and e.person_id = d.person_id and e.status <> 'CANCELLED') as last_end,
                               exists (select 1 from hr.employment e where e.tenant_id = d.tenant_id
                                          and e.person_id = d.person_id
                                          and e.status in ('PRE_HIRE','ACTIVE','SUSPENDED')) as live
                          from hr.hr_document d
                          join hr.employee_document_category c on c.tenant_id = d.tenant_id and c.code = d.category_code
                         where d.tenant_id = :t and d.status = 'ACTIVE' and d.retention_until is null""")
                .param("t", t).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("id", UUID.class));
                    m.put("person", rs.getObject("person_id", UUID.class));
                    m.put("years", rs.getObject("retention_years", Integer.class));
                    m.put("anchor", rs.getString("retention_anchor"));
                    m.put("statutory", rs.getBoolean("statutory"));
                    m.put("class", rs.getString("retention_class_code"));
                    m.put("uploaded", rs.getObject("uploaded", LocalDate.class));
                    m.put("lastEnd", rs.getObject("last_end", LocalDate.class));
                    m.put("live", rs.getBoolean("live"));
                    return m;
                }).list();
        int set = 0;
        Map<UUID, LocalDate> anchoredPersons = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Integer years = effective((Integer) r.get("years"), (Boolean) r.get("statutory"), floor);
            LocalDate anchor = "UPLOAD".equals(r.get("anchor")) ? (LocalDate) r.get("uploaded")
                    : Boolean.TRUE.equals(r.get("live")) ? null : (LocalDate) r.get("lastEnd");
            if (anchor == null || years == null) {
                continue;
            }
            db.jdbc().sql("""
                            update hr.hr_document set retention_anchor_date = :an, retention_until = :u,
                                   retention_class_code = coalesce(retention_class_code, :rc), updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("an", anchor).param("u", anchor.plusYears(years)).param("rc", r.get("class"))
                    .param("t", t).param("id", r.get("id")).update();
            if ("EMPLOYMENT_END".equals(r.get("anchor"))) {
                anchoredPersons.put((UUID) r.get("person"), anchor);
            }
            set++;
        }
        // BR-CORE-104: Core's retention of the stored files (EMPLOYEE_FILE) runs from the same anchor (employment end)
        DocumentRetention core = coreRetention.getIfAvailable();
        if (core != null) {
            anchoredPersons.forEach((p, d) -> core.anchorSubject(p, "EMPLOYEE_FILE", d));
        }
        return set;
    }

    /**
     * CORE-P2-42 (BR-PPL-133, BR-CORE-104): a rehire makes the person's file live again, so the retention that ran
     * from the end of the previous employment no longer applies. Clears the anchor and end of the person's documents
     * of EMPLOYMENT_END categories and Core's {@code EMPLOYEE_FILE} anchor ({@code null} = cleared). If the rehire is
     * cancelled, the daily {@link #computeRetention} anchors them again on the last employment end. Returns the
     * number of People documents cleared. Called inside the hire transaction, no own permission check.
     */
    public int reopenRetentionOnRehire(UUID personId) {
        int n = db.jdbc().sql("""
                        update hr.hr_document d set retention_anchor_date = null, retention_until = null,
                               updated_at = now()
                          from hr.employee_document_category c
                         where d.tenant_id = :t and d.person_id = :p and d.status = 'ACTIVE'
                           and c.tenant_id = d.tenant_id and c.code = d.category_code
                           and c.retention_anchor = 'EMPLOYMENT_END' and d.retention_anchor_date is not null""")
                .param("t", support.tenant()).param("p", personId).update();
        DocumentRetention core = coreRetention.getIfAvailable();
        if (core != null) {
            core.anchorSubject(personId, "EMPLOYEE_FILE", null);
        }
        return n;
    }

    /** Documents past their retention end on {@code today}, with whether a legal hold keeps them. */
    @HrTransactional(readOnly = true)
    public List<PurgeCandidate> purgeCandidates(LocalDate today) {
        if (!authz.hasTenantWidePermission(PeoplePermissions.RETENTION_EXECUTE)) {
            throw DocumentKeys.forbidden("Reviewing the purge needs a tenant-wide " + PeoplePermissions.RETENTION_EXECUTE);
        }
        return candidates(today);
    }

    private List<PurgeCandidate> candidates(LocalDate today) {
        return db.jdbc().sql("""
                        select d.id, d.person_id, d.category_code, d.retention_until,
                               exists (select 1 from hr.employee_document_hold h where h.tenant_id = d.tenant_id
                                          and h.person_id = d.person_id and h.status = 'ACTIVE'
                                          and (h.category_code is null or h.category_code = d.category_code)) as held
                          from hr.hr_document d
                         where d.tenant_id = :t and d.status in ('ACTIVE','WITHDRAWN','SUPERSEDED')
                           and d.retention_until is not null and d.retention_until < :d
                         order by d.retention_until, d.id""")
                .param("t", support.tenant()).param("d", today)
                .query((rs, n) -> new PurgeCandidate(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, LocalDate.class), rs.getBoolean(5)))
                .list();
    }

    /** Runs the purge as the retention operator ({@code hr.retention.execute}, tenant-wide). */
    @HrTransactional
    public PurgeResult purge(LocalDate today) {
        if (!authz.hasTenantWidePermission(PeoplePermissions.RETENTION_EXECUTE)) {
            throw DocumentKeys.forbidden("Running the purge needs a tenant-wide " + PeoplePermissions.RETENTION_EXECUTE);
        }
        return purgeDue(today, "manual:" + Ids.newId());
    }

    /** The daily purge of documents past retention and not held (job step; no user check). */
    @HrTransactional
    public PurgeResult purgeDue(LocalDate today, String runRef) {
        List<PurgeCandidate> due = candidates(today);
        List<UUID> purged = new ArrayList<>();
        int held = 0;
        for (PurgeCandidate c : due) {
            if (c.held()) {
                held++;
                continue;
            }
            UUID documentId = db.jdbc().sql("""
                            update hr.hr_document set status = 'PURGED', purged_at = now(), version = version + 1,
                                   updated_at = now()
                             where tenant_id = :t and id = :id returning document_id""")
                    .param("t", support.tenant()).param("id", c.hrDocumentId()).query(UUID.class).single();
            // BR-CORE-104: Core purges the stored file from the anchor set by computeRetention (DocumentRetention);
            // People's row is PURGED and no longer links to it.
            appendLog("DOCUMENT", c.personId(), c.hrDocumentId(), documentId, c.categoryCode(), c.retentionUntil(),
                    "PURGED", runRef);
            purged.add(c.hrDocumentId());
        }
        if (!purged.isEmpty()) {
            audit.record(new BusinessAction("PURGE_EMPLOYEE_DOCUMENTS", "hr", "hr_document", null, null,
                    Map.of("runRef", runRef, "purged", String.valueOf(purged.size()), "held", String.valueOf(held))));
        }
        return new PurgeResult(runRef, purged.size(), held, purged);
    }

    /** Appends to the tenant's purge chain (also used by the person retention purge). */
    public void appendLog(String target, UUID personId, UUID hrDocumentId, UUID documentId, String categoryCode,
            LocalDate retentionUntil, String outcome, String runRef) {
        UUID t = support.tenant();
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "hr.purge_log." + t)
                .query((rs, n) -> 1).single();
        record Last(long seq, String hash) {
        }
        Last last = db.jdbc().sql("""
                        select seq, row_hash from hr.employee_document_purge_log where tenant_id = :t
                         order by seq desc limit 1""")
                .param("t", t).query((rs, n) -> new Last(rs.getLong(1), rs.getString(2))).optional()
                .orElse(new Last(0, null));
        long seq = last.seq() + 1;
        Instant at = Instant.now().truncatedTo(ChronoUnit.MICROS);
        PurgeEntry e = new PurgeEntry(seq, target, personId, hrDocumentId, documentId, categoryCode, retentionUntil,
                outcome, runRef, at, null);
        String hash = hash(last.hash(), e);
        db.jdbc().sql("""
                        insert into hr.employee_document_purge_log (tenant_id, seq, target, person_id, hr_document_id,
                               document_id, category_code, retention_until, outcome, run_ref, purged_at, purged_by,
                               prev_hash, row_hash)
                        values (:t, :seq, :tg, :p, :hd, :d, :c, :u, :o, :r, :at, :a, :prev, :h)""")
                .param("t", t).param("seq", seq).param("tg", target).param("p", personId).param("hd", hrDocumentId)
                .param("d", documentId).param("c", categoryCode).param("u", retentionUntil).param("o", outcome)
                .param("r", runRef).param("at", Timestamp.from(at)).param("a", support.actor())
                .param("prev", last.hash()).param("h", hash).update();
    }

    @HrTransactional(readOnly = true)
    public List<PurgeEntry> purgeLog(UUID personId) {
        if (!authz.hasTenantWidePermission(PeoplePermissions.RETENTION_EXECUTE)) {
            throw DocumentKeys.forbidden("The purge log needs a tenant-wide " + PeoplePermissions.RETENTION_EXECUTE);
        }
        return db.jdbc().sql("select * from hr.employee_document_purge_log where tenant_id = :t"
                        + (personId == null ? "" : " and person_id = :p") + " order by seq")
                .param("t", support.tenant()).param("p", personId).query(this::entry).list();
    }

    /** Recomputes the purge chain: every row's hash over the previous hash and its own fields. */
    @HrTransactional(readOnly = true)
    public ChainCheck verifyChain() {
        List<PurgeEntry> all = purgeLog(null);
        String prev = null;
        for (PurgeEntry e : all) {
            if (!hash(prev, e).equals(e.rowHash())) {
                return new ChainCheck(all.size(), false, e.seq());
            }
            prev = e.rowHash();
        }
        return new ChainCheck(all.size(), true, null);
    }

    static String hash(String prev, PurgeEntry e) {
        String canonical = String.join("|", prev == null ? "" : prev, String.valueOf(e.seq()), e.target(),
                String.valueOf(e.personId()), String.valueOf(e.hrDocumentId()), String.valueOf(e.documentId()),
                String.valueOf(e.categoryCode()), String.valueOf(e.retentionUntil()), e.outcome(), e.runRef(),
                String.valueOf(e.purgedAt().getEpochSecond()), String.valueOf(e.purgedAt().getNano()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ============================================================================================= internals

    /**
     * The legal floor of statutory categories (years); null when the legal pack has no value: statutory documents are
     * then kept (no retention end) until it is published.
     */
    public Integer floor() {
        return legal.find(DocumentKeys.LP_RETENTION_YEARS, Scope.tenant(), support.today()).map(v -> v.asInt())
                .orElse(null);
    }

    private static Integer effective(Integer years, boolean statutory, Integer floor) {
        if (statutory) {
            return floor == null ? null : Math.max(years == null ? 0 : years, floor);
        }
        return years;
    }

    private void ensureDefaults() {
        UUID t = support.tenant();
        for (Object[] d : DEFAULTS) {
            db.jdbc().sql("""
                            insert into hr.employee_document_category (tenant_id, code, name_vi, name_en, retention_years,
                                   retention_anchor, statutory, confidentiality, ess_visible, retention_class_code)
                            values (:t, :c, :vi, :en, :y, :an, :st, :cf, :ess, 'EMPLOYEE_FILE')
                            on conflict (tenant_id, code) do nothing""")
                    .param("t", t).param("c", d[0]).param("vi", d[1]).param("en", d[2]).param("y", d[3])
                    .param("an", d[4]).param("st", d[5]).param("cf", d[6]).param("ess", d[7]).update();
        }
    }

    private Optional<CategoryView> findCategory(String code) {
        Integer floor = floor();
        return db.jdbc().sql("select * from hr.employee_document_category where tenant_id = :t and code = :c")
                .param("t", support.tenant()).param("c", code).query((rs, n) -> category(rs, floor)).optional();
    }

    private Category requireCategory(String code) {
        ensureDefaults();
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        return db.jdbc().sql("""
                        select code, retention_years, retention_anchor, statutory, confidentiality, ess_visible
                          from hr.employee_document_category where tenant_id = :t and code = :c and active""")
                .param("t", support.tenant()).param("c", c)
                .query((rs, n) -> new Category(rs.getString(1), rs.getObject(2, Integer.class), rs.getString(3),
                        rs.getBoolean(4), rs.getString(5), rs.getBoolean(6)))
                .optional()
                .orElseThrow(() -> ApiException.unprocessable("invalid-category", "Unknown or inactive document "
                        + "category " + code));
    }

    private void requireEmploymentOf(UUID personId, UUID employmentId) {
        boolean ok = Boolean.TRUE.equals(db.jdbc().sql("""
                        select exists (select 1 from hr.employment where tenant_id = :t and id = :e and person_id = :p)""")
                .param("t", support.tenant()).param("e", employmentId).param("p", personId).query(Boolean.class)
                .single());
        if (!ok) {
            throw ApiException.unprocessable("invalid-employment", "The employment is not the person's");
        }
    }

    private UUID insert(UUID personId, UUID employmentId, Category cat, UUID documentId, String title,
            String sourceEntity, UUID sourceId) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.hr_document (tenant_id, id, person_id, employment_id, category_code, document_id,
                               title, confidentiality, source_entity, source_id, created_by, updated_by)
                        values (:t, :id, :p, :e, :c, :d, :title, :cf, :se, :si, :a, :a)""")
                .param("t", support.tenant()).param("id", id).param("p", personId).param("e", employmentId)
                .param("c", cat.code()).param("d", documentId).param("title", title)
                .param("cf", cat.confidentiality()).param("se", sourceEntity).param("si", sourceId)
                .param("a", support.actor()).update();
        computeRetention(support.today());
        return id;
    }

    /** Without throwing (a caught 404 would mark the transaction rollback-only). */
    private boolean canManage(UUID personId) {
        List<UUID> employments = db.jdbc().sql("select id from hr.employment where tenant_id = :t and person_id = :p")
                .param("t", support.tenant()).param("p", personId).query(UUID.class).list();
        return employments.isEmpty() ? authz.hasTenantWidePermission(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE)
                : employments.stream().anyMatch(e -> access.can(PeoplePermissions.EMPLOYEE_DOCUMENT_MANAGE, e,
                        support.today()));
    }

    private DocumentView require(UUID id) {
        return query("d.id = :id", Map.of("id", id)).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Employee document", id));
    }

    private HoldView requireHold(UUID id) {
        return db.jdbc().sql("select * from hr.employee_document_hold where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query(this::hold).optional()
                .orElseThrow(() -> ApiException.notFound("Legal hold", id));
    }

    private List<DocumentView> query(String where, Map<String, Object> params) {
        var spec = db.jdbc().sql("""
                        select d.*, exists (select 1 from hr.employee_document_hold h where h.tenant_id = d.tenant_id
                                               and h.person_id = d.person_id and h.status = 'ACTIVE'
                                               and (h.category_code is null or h.category_code = d.category_code)) as held
                          from hr.hr_document d where d.tenant_id = :t and """ + " " + where
                        + " order by d.created_at desc, d.id")
                .param("t", support.tenant());
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(this::document).list();
    }

    private DocumentView document(ResultSet rs, int n) throws SQLException {
        return new DocumentView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("category_code"),
                rs.getObject("document_id", UUID.class), rs.getString("title"), rs.getString("confidentiality"),
                rs.getString("source_entity"), rs.getObject("source_id", UUID.class), rs.getInt("version_no"),
                rs.getString("status"), rs.getObject("retention_anchor_date", LocalDate.class),
                rs.getObject("retention_until", LocalDate.class), rs.getBoolean("held"),
                rs.getTimestamp("created_at").toInstant(), rs.getInt("version"));
    }

    private CategoryView category(ResultSet rs, Integer floor) throws SQLException {
        Integer years = rs.getObject("retention_years", Integer.class);
        boolean statutory = rs.getBoolean("statutory");
        return new CategoryView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name_vi"),
                rs.getString("name_en"), years, effective(years, statutory, floor), rs.getString("retention_anchor"),
                statutory, rs.getString("confidentiality"), rs.getBoolean("ess_visible"),
                rs.getString("retention_class_code"), rs.getBoolean("active"), rs.getInt("version"));
    }

    private HoldView hold(ResultSet rs, int n) throws SQLException {
        Timestamp rel = rs.getTimestamp("released_at");
        return new HoldView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getString("category_code"), rs.getString("reason"), rs.getString("case_ref"), rs.getString("status"),
                rs.getTimestamp("placed_at").toInstant(), rs.getObject("placed_by", UUID.class),
                rel == null ? null : rel.toInstant(), rs.getObject("released_by", UUID.class),
                rs.getString("release_reason"), rs.getInt("version"));
    }

    private PurgeEntry entry(ResultSet rs, int n) throws SQLException {
        return new PurgeEntry(rs.getLong("seq"), rs.getString("target"), rs.getObject("person_id", UUID.class),
                rs.getObject("hr_document_id", UUID.class), rs.getObject("document_id", UUID.class),
                rs.getString("category_code"), rs.getObject("retention_until", LocalDate.class),
                rs.getString("outcome"), rs.getString("run_ref"), rs.getTimestamp("purged_at").toInstant(),
                rs.getString("row_hash"));
    }
}
