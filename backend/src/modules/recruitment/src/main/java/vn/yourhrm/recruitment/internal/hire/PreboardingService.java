package vn.yourhrm.recruitment.internal.hire;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.recruitment.internal.hire.PreboardingRules.ScanLimits;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.ApplicationFacts;
import vn.yourhrm.recruitment.internal.hire.PreboardingRules.ItemType;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher;
import vn.yourhrm.recruitment.internal.candidate.CandidateCipher.Sealed;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Pre-boarding (P-REC-09, BR-REC-048/049): the tenant's configurable checklist, the checklist of an application that
 * opens once the offer is ACCEPTED, the candidate's values (P3, encrypted under the candidate subject key, with
 * format checks: CCCD 12 digits, MST, SI number, bank account), HR verification and the READY_TO_HIRE status when
 * every mandatory item is verified or waived. Scans only, never a deposit or an original (C-02); the judicial record
 * is off by default (C-13). Access follows the Core data scope of the requisition's org unit (BR-REC-011).
 */
@Service
public class PreboardingService {

    /** Default validity of a portal link. */
    static final Duration LINK_VALIDITY = Duration.ofDays(7);

    public record ItemTypeView(UUID id, String code, String nameVi, String nameEn, String valueKind,
            String handoffGroup, boolean requiresDocument, boolean mandatory, boolean sensitive, boolean enabled,
            String legalBasisNote, int sortOrder, int version, int scanMaxFiles, long scanMaxBytes,
            List<String> scanMediaTypes) {
    }

    /** A scan of an item (HR and the candidate's own view; the file is opened through the candidate files). */
    public record ScanView(UUID candidateFileId, UUID documentId, String fileName, String mediaType, Long sizeBytes,
            String scanStatus, String uploadedVia, Instant uploadedAt) {
    }

    /** Where the next scan of an item goes and what it may be (D-rec-dev4-03); read in the upload's transaction. */
    record ScanSlot(UUID itemId, UUID applicationId, UUID candidateId, String itemCode, String valueKind,
            ScanLimits limits, int activeScans, boolean freshSet) {
    }

    /** An item with its value MASKED (last 4 only). */
    public record ItemView(UUID id, String itemTypeCode, String nameVi, String nameEn, String valueKind,
            String handoffGroup, boolean requiresDocument, boolean mandatory, boolean sensitive, boolean hasValue,
            String valueLast4, UUID documentId, String status, String rejectionReason, UUID verifiedBy,
            Instant verifiedAt, int version) {
    }

    public record ChecklistView(UUID applicationId, String applicationStatus, String preboardingStatus,
            boolean ready, List<ItemView> items) {
    }

    /** The unmasked value of an item (audited). */
    public record ItemValue(UUID itemId, String itemTypeCode, Map<String, String> value) {
    }

    private final RecDb db;
    private final ApplicationLifecycle applications;
    private final CandidateCipher cipher;
    private final PortalTokens portal;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final JsonMapper json;
    private final ObjectProvider<Documents> documents;

    public PreboardingService(RecDb db, ApplicationLifecycle applications, CandidateCipher cipher, PortalTokens portal,
            AuthorizationService authz, AuditLog audit, JsonMapper json, ObjectProvider<Documents> documents) {
        this.db = db;
        this.applications = applications;
        this.cipher = cipher;
        this.portal = portal;
        this.authz = authz;
        this.audit = audit;
        this.json = json;
        this.documents = documents;
    }

    // ------------------------------------------------------------------ checklist configuration

    /** The tenant's checklist; the defaults are created on first use. */
    @RecTransactional
    public List<ItemTypeView> types() {
        ensureDefaults();
        return db.jdbc().sql("""
                        select id, code, name_vi, name_en, value_kind, handoff_group, requires_document, is_mandatory,
                               is_sensitive, is_enabled, legal_basis_note, sort_order, version, scan_max_files,
                               scan_max_bytes, scan_media_types
                          from rec.preboarding_item_type where tenant_id = :t order by sort_order, code""")
                .param("t", tenant())
                .query((rs, n) -> new ItemTypeView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getBoolean(8),
                        rs.getBoolean(9), rs.getBoolean(10), rs.getString(11), rs.getInt(12), rs.getInt(13),
                        rs.getInt(14), rs.getLong(15), List.of((String[]) rs.getArray(16).getArray())))
                .list();
    }

    /**
     * {@link #saveType(ItemType)} plus the item's scan upload limits (D-rec-dev4-03); {@code limits} null keeps them.
     * 422 {@code invalid-scan-limits} / {@code invalid-scan-media-type}.
     */
    @RecTransactional
    public ItemTypeView saveType(ItemType t, ScanLimits limits) {
        if (limits != null) {
            String problem = PreboardingRules.checkLimits(limits);
            if (problem != null) {
                throw ApiException.unprocessable(problem, "Scans: 1-10 files of at most "
                        + PreboardingRules.SCAN_MAX_BYTES + " bytes, PDF / JPEG / PNG");
            }
        }
        ItemTypeView saved = saveType(t);
        if (limits == null) {
            return saved;
        }
        db.jdbc().sql("""
                        update rec.preboarding_item_type
                           set scan_max_files = :f, scan_max_bytes = :b, scan_media_types = cast(:m as text[]),
                               updated_by = :u
                         where tenant_id = :t and code = :c""")
                .param("f", limits.maxFiles()).param("b", limits.maxBytes())
                .param("m", limits.mediaTypes().toArray(String[]::new)).param("u", user()).param("t", tenant())
                .param("c", t.code()).update();
        return types().stream().filter(v -> v.code().equals(t.code())).findFirst().orElseThrow();
    }

    /** Creates or updates the item {@code t.code()}; 422 for a deposit / original item or a judicial record without basis. */
    @RecTransactional
    public ItemTypeView saveType(ItemType t) {
        ensureDefaults();
        String problem = PreboardingRules.checkType(t);
        if (problem != null) {
            throw ApiException.unprocessable(problem, switch (problem) {
                case "deposit-or-original-not-allowed" ->
                        "A pre-boarding item may not be a deposit or an original document (Labour Code Art. 17)";
                case "judicial-record-needs-legal-basis" ->
                        "The judicial record may only be requested with a legal-basis note (C-13)";
                default -> "Invalid checklist item";
            });
        }
        boolean sensitive = t.sensitive() || List.of("JUDICIAL_RECORD", "HEALTH_CERT", "ID_SCAN").contains(t.code());
        db.jdbc().sql("""
                        insert into rec.preboarding_item_type (tenant_id, code, name_vi, name_en, value_kind,
                               handoff_group, requires_document, is_mandatory, is_sensitive, is_enabled,
                               legal_basis_note, sort_order, created_by, updated_by)
                        values (:t, :c, :nv, :ne, :k, :g, :d, :m, :s, :e, :l, :o, :u, :u)
                        on conflict (tenant_id, code) do update
                           set name_vi = excluded.name_vi, name_en = excluded.name_en, value_kind = excluded.value_kind,
                               handoff_group = excluded.handoff_group, requires_document = excluded.requires_document,
                               is_mandatory = excluded.is_mandatory, is_sensitive = excluded.is_sensitive,
                               is_enabled = excluded.is_enabled, legal_basis_note = excluded.legal_basis_note,
                               sort_order = excluded.sort_order, updated_by = excluded.updated_by,
                               version = rec.preboarding_item_type.version + 1""")
                .param("t", tenant()).param("c", t.code()).param("nv", t.nameVi()).param("ne", t.nameEn())
                .param("k", t.valueKind()).param("g", t.handoffGroup()).param("d", t.requiresDocument())
                .param("m", t.mandatory()).param("s", sensitive).param("e", t.enabled())
                .param("l", t.legalBasisNote()).param("o", t.sortOrder()).param("u", user()).update();
        return types().stream().filter(v -> v.code().equals(t.code())).findFirst().orElseThrow();
    }

    // ------------------------------------------------------------------ checklist of an application

    /**
     * Opens the checklist of an application whose offer was ACCEPTED (BR-REC-048): one item per enabled checklist
     * item; idempotent (items already there are kept).
     */
    @RecTransactional
    public ChecklistView open(UUID applicationId) {
        ApplicationFacts a = application(applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        if (applications.acceptedOffer(applicationId).isEmpty()) {
            throw ApiException.conflict("offer-not-accepted", "The checklist opens after the offer is accepted");
        }
        ensureDefaults();
        db.jdbc().sql("""
                        insert into rec.preboarding_item (tenant_id, application_id, item_type_code, is_mandatory,
                               is_sensitive, created_by, updated_by)
                        select tenant_id, :a, code, is_mandatory, is_sensitive, :u, :u
                          from rec.preboarding_item_type where tenant_id = :t and is_enabled
                        on conflict (tenant_id, application_id, item_type_code) do nothing""")
                .param("a", applicationId).param("u", user()).param("t", tenant()).update();
        if ("NOT_STARTED".equals(a.preboardingStatus())) {
            applications.setPreboardingStatus(applicationId, "IN_PROGRESS");
        }
        return refreshReadiness(applicationId);
    }

    @RecTransactional(readOnly = true)
    public ChecklistView checklist(UUID applicationId) {
        application(applicationId, RecruitmentPermissions.PREBOARDING_VIEW);
        return view(applicationId);
    }

    /** The checklist without a user check (candidate portal: the link authorised the caller); in a transaction. */
    ChecklistView checklistUnchecked(UUID applicationId) {
        return view(applicationId);
    }

    /** A portal link for the candidate of the application (PREBOARDING); the caller sends it (Core notification). */
    @RecTransactional
    public String portalLink(UUID applicationId) {
        ApplicationFacts a = application(applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        if (!List.of("IN_PROGRESS", "READY").contains(currentPreboardingStatus(applicationId))) {
            throw ApiException.conflict("checklist-not-open", "Open the pre-boarding checklist first");
        }
        String link = portal.issue(tenant(), a.candidateId(), applicationId, "PREBOARDING", LINK_VALIDITY, user());
        audit.record(new BusinessAction("ISSUE_PORTAL_LINK", "rec", "application", applicationId, a.legalEntityId(),
                Map.of("purpose", "PREBOARDING")));
        return link;
    }

    /** HR enters or corrects a value on the candidate's behalf (e.g. paper form). */
    @RecTransactional
    public ChecklistView submitByHr(UUID applicationId, String itemCode, String value, Map<String, String> details,
            UUID documentId) {
        application(applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        return submit(applicationId, itemCode, value, details, documentId);
    }

    /**
     * Stores a value / scan of an item (candidate portal or HR): validated, encrypted under the candidate's subject
     * key, item back to SUBMITTED. A VERIFIED item cannot be changed. Inside a Recruitment transaction.
     */
    ChecklistView submit(UUID applicationId, String itemCode, String value, Map<String, String> details,
            UUID documentId) {
        ItemRow item = item(applicationId, itemCode);
        if ("VERIFIED".equals(item.status) || "WAIVED".equals(item.status)) {
            throw ApiException.conflict("item-closed", "The item was already verified or waived");
        }
        UUID candidate = applications.facts(applicationId).orElseThrow().candidateId();
        byte[] sealed = item.valueEnc;
        String last4 = item.valueLast4;
        if (!"NONE".equals(item.valueKind) && (value != null || details != null)) {
            Map<String, String> normalised;
            try {
                normalised = PreboardingRules.normalise(item.valueKind, value, details);
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable(e.getMessage(), "The value of " + itemCode + " is not valid");
            }
            Sealed s = cipher.encrypt(tenant(), candidate, column(itemCode), json.writeValueAsString(normalised));
            sealed = ByteBuffer.allocate(4 + s.ciphertext().length).putInt(s.keyVersion()).put(s.ciphertext())
                    .array();
            last4 = PreboardingRules.hint(item.valueKind, normalised.get("value"));
        }
        UUID doc = documentId != null ? documentId : item.documentId;
        if (item.requiresDocument && doc == null && sealed == null) {
            throw ApiException.unprocessable("scan-required", "A scan of " + itemCode + " is required");
        }
        db.jdbc().sql("""
                        update rec.preboarding_item
                           set value_enc = :v, value_last4 = :l, document_id = :d, status = 'SUBMITTED',
                               rejection_reason = null, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("v", sealed).param("l", last4).param("d", doc).param("u", user()).param("t", tenant())
                .param("id", item.id).update();
        return refreshReadiness(applicationId);
    }

    // ------------------------------------------------------------------ scans (D-rec-dev4-03)

    /** The current scans of an application's item, for HR ({@code rec.preboarding.view}, data scope). */
    @RecTransactional(readOnly = true)
    public List<ScanView> scans(UUID applicationId, String itemCode) {
        application(applicationId, RecruitmentPermissions.PREBOARDING_VIEW);
        return scans(item(applicationId, itemCode).id);
    }

    /**
     * Checks that the candidate may add a scan to the item and returns its limits; inside the upload's transaction,
     * before the file is stored. 404 unknown item, 409 {@code item-closed} (verified / waived),
     * 422 {@code scan-not-expected} (the item takes no scan), 409 {@code scan-limit-reached}.
     */
    ScanSlot scanSlot(UUID applicationId, String itemCode) {
        ItemRow item = item(applicationId, itemCode);
        if ("VERIFIED".equals(item.status) || "WAIVED".equals(item.status)) {
            throw ApiException.conflict("item-closed", "The item was already verified or waived");
        }
        if (!item.requiresDocument) {
            throw ApiException.unprocessable("scan-not-expected", "The item " + itemCode + " takes no scan");
        }
        ScanLimits limits = db.jdbc().sql("""
                        select scan_max_files, scan_max_bytes, scan_media_types from rec.preboarding_item_type
                         where tenant_id = :t and code = :c""")
                .param("t", tenant()).param("c", itemCode)
                .query((rs, n) -> new ScanLimits(rs.getInt(1), rs.getLong(2),
                        List.of((String[]) rs.getArray(3).getArray())))
                .optional().orElse(PreboardingRules.DEFAULT_SCAN_LIMITS);
        boolean fresh = "REJECTED".equals(item.status);
        int active = fresh ? 0 : activeScans(item.id).size();
        if (active >= limits.maxFiles()) {
            throw ApiException.conflict("scan-limit-reached",
                    "The item " + itemCode + " takes at most " + limits.maxFiles() + " scans");
        }
        UUID candidate = applications.facts(applicationId).orElseThrow().candidateId();
        return new ScanSlot(item.id, applicationId, candidate, itemCode, item.valueKind, limits, active, fresh);
    }

    /**
     * Links a stored scan to its item and submits the item (SUBMITTED, HR verifies). A rejected item starts a fresh
     * set: its earlier scans leave the set (kept as candidate files until retention). Inside the upload's transaction.
     */
    ChecklistView linkScan(ScanSlot slot, UUID candidateFileId, UUID documentId, String via) {
        if (slot.freshSet()) {
            db.jdbc().sql("""
                            update rec.preboarding_item_document set removed_at = now(), updated_by = :u
                             where tenant_id = :t and preboarding_item_id = :i and removed_at is null""")
                    .param("u", user()).param("t", tenant()).param("i", slot.itemId()).update();
        }
        db.jdbc().sql("""
                        insert into rec.preboarding_item_document (tenant_id, preboarding_item_id, candidate_file_id,
                               document_id, uploaded_via, created_by, updated_by)
                        values (:t, :i, :f, :d, :v, :u, :u)""")
                .param("t", tenant()).param("i", slot.itemId()).param("f", candidateFileId).param("d", documentId)
                .param("v", via).param("u", user()).update();
        return submit(slot.applicationId(), slot.itemCode(), null, null, documentId);
    }

    /** The current scans of an item with their Core document state. */
    List<ScanView> scans(UUID itemId) {
        Documents docs = documents.getIfAvailable();
        return activeScans(itemId).stream().map(r -> {
            var d = docs == null ? null : docs.find(r.documentId()).orElse(null);
            // the last version: a scan still being checked is not the document's current version yet
            var v = d == null || d.versions() == null ? null : d.versions().stream()
                    .max(java.util.Comparator.comparingInt(Documents.DocumentVersionView::versionNo)).orElse(null);
            return new ScanView(r.candidateFileId(), r.documentId(), v == null ? null : v.fileName(),
                    v == null ? null : v.mediaType(), v == null ? null : v.sizeBytes(),
                    v == null ? "UNKNOWN" : v.scanStatus(), r.uploadedVia(), r.uploadedAt());
        }).toList();
    }

    private record ScanRow(UUID candidateFileId, UUID documentId, String uploadedVia, Instant uploadedAt) {
    }

    private List<ScanRow> activeScans(UUID itemId) {
        return db.jdbc().sql("""
                        select candidate_file_id, document_id, uploaded_via, created_at
                          from rec.preboarding_item_document
                         where tenant_id = :t and preboarding_item_id = :i and removed_at is null
                         order by created_at, id""")
                .param("t", tenant()).param("i", itemId)
                .query((rs, n) -> new ScanRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getTimestamp(4).toInstant()))
                .list();
    }

    @RecTransactional
    public ChecklistView verify(UUID itemId) {
        ItemRow item = itemById(itemId);
        application(item.applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        if (!"SUBMITTED".equals(item.status)) {
            throw ApiException.conflict("item-not-submitted", "Only a submitted item can be verified");
        }
        if (item.requiresDocument && item.documentId == null) {
            throw ApiException.unprocessable("scan-required", "The scan is missing");
        }
        for (ScanView s : scans(itemId)) {
            if (!"CLEAN".equals(s.scanStatus())) {
                throw ApiException.conflict("scan-not-clean",
                        "A scan of the item is not cleared by the antivirus scan yet (" + s.scanStatus() + ")");
            }
        }
        setStatus(itemId, "VERIFIED", null, true);
        return refreshReadiness(item.applicationId);
    }

    @RecTransactional
    public ChecklistView reject(UUID itemId, String reason) {
        ItemRow item = itemById(itemId);
        application(item.applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A rejection needs a reason");
        }
        if (!List.of("SUBMITTED", "VERIFIED").contains(item.status)) {
            throw ApiException.conflict("item-not-submitted", "Only a submitted or verified item can be rejected");
        }
        setStatus(itemId, "REJECTED", reason.strip(), false);
        return refreshReadiness(item.applicationId);
    }

    /** An optional item, or a mandatory one HR decides not to collect, with a reason. */
    @RecTransactional
    public ChecklistView waive(UUID itemId, String reason) {
        ItemRow item = itemById(itemId);
        application(item.applicationId, RecruitmentPermissions.PREBOARDING_VERIFY);
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Waiving an item needs a reason");
        }
        setStatus(itemId, "WAIVED", null, false);
        audit.record(new BusinessAction("WAIVE", "rec", "preboarding_item", itemId, null,
                Map.of("itemType", item.itemTypeCode, "reason", reason.strip())));
        return refreshReadiness(item.applicationId);
    }

    /** The unmasked value of an item: {@code rec.preboarding.view_sensitive}, audited (NFR-REC-004, BR-REC-063). */
    @RecTransactional(readOnly = true)
    public ItemValue reveal(UUID itemId) {
        ItemRow item = itemById(itemId);
        ApplicationFacts a = application(item.applicationId, RecruitmentPermissions.PREBOARDING_VIEW_SENSITIVE);
        audit.record(new BusinessAction("VIEW_SENSITIVE", "rec", "preboarding_item", itemId, a.legalEntityId(),
                Map.of("itemType", item.itemTypeCode)));
        return new ItemValue(itemId, item.itemTypeCode, decrypt(a.candidateId(), item));
    }

    /** Decrypted value of an item of a candidate (hand-off pull, DSR export); empty map when none. */
    Map<String, String> decrypt(UUID candidateId, ItemRow item) {
        if (item.valueEnc == null) {
            return Map.of();
        }
        ByteBuffer b = ByteBuffer.wrap(item.valueEnc);
        int keyVersion = b.getInt();
        byte[] ct = Arrays.copyOfRange(item.valueEnc, 4, item.valueEnc.length);
        String plain = cipher.decrypt(tenant(), candidateId, column(item.itemTypeCode), ct, keyVersion);
        return json.readValue(plain, new TypeReference<LinkedHashMap<String, String>>() {
        });
    }

    /**
     * Every pre-boarding item of the candidate with its decrypted value, for the candidate's own access request
     * (DSR export, BR-REC-060) only: code → {status, value fields}. A shredded key yields no values.
     */
    public List<Map<String, Object>> exportOf(UUID candidateId) {
        List<ItemRow> rows = db.jdbc().sql(ITEM_SQL + """
                         join rec.application ap on ap.tenant_id = i.tenant_id and ap.id = i.application_id
                        where i.tenant_id = :t and ap.candidate_id = :c order by i.item_type_code""")
                .param("t", tenant()).param("c", candidateId).query(ItemRow::map).list();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (ItemRow r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("applicationId", r.applicationId());
            m.put("item", r.itemTypeCode());
            m.put("status", r.status());
            m.put("documentId", r.documentId());
            try {
                m.put("value", decrypt(candidateId, r));
            } catch (RuntimeException e) {
                m.put("value", null);
            }
            out.add(m);
        }
        return out;
    }

    /** Items of an application (inside a Recruitment transaction). */
    List<ItemRow> items(UUID applicationId) {
        return db.jdbc().sql(ITEM_SQL + " where i.tenant_id = :t and i.application_id = :a order by ty.sort_order, "
                        + "i.item_type_code")
                .param("t", tenant()).param("a", applicationId).query(ItemRow::map).list();
    }

    /** Whether every mandatory item is verified or waived. */
    boolean ready(UUID applicationId) {
        List<ItemRow> items = items(applicationId);
        return !items.isEmpty() && items.stream().filter(i -> i.mandatory)
                .allMatch(i -> "VERIFIED".equals(i.status) || "WAIVED".equals(i.status));
    }

    // ------------------------------------------------------------------ internals

    private ChecklistView refreshReadiness(UUID applicationId) {
        ApplicationFacts a = applications.facts(applicationId).orElseThrow();
        String current = a.preboardingStatus();
        boolean ready = ready(applicationId);
        if (ready && !"READY".equals(current)) {
            applications.setPreboardingStatus(applicationId, "READY");
            if ("OFFERED".equals(a.status()) || "ACTIVE".equals(a.status())) {
                applications.moveTo(applicationId, "READY_TO_HIRE", "PREBOARDING_READY");
            }
        } else if (!ready && "READY".equals(current)) {
            applications.setPreboardingStatus(applicationId, "IN_PROGRESS");
            if ("READY_TO_HIRE".equals(a.status())) {
                applications.moveTo(applicationId, "OFFERED", "PREBOARDING_REOPENED");
            }
        }
        return view(applicationId);
    }

    private ChecklistView view(UUID applicationId) {
        ApplicationFacts a = applications.facts(applicationId).orElseThrow();
        List<ItemView> items = items(applicationId).stream().map(i -> new ItemView(i.id, i.itemTypeCode, i.nameVi,
                i.nameEn, i.valueKind, i.handoffGroup, i.requiresDocument, i.mandatory, i.sensitive,
                i.valueEnc != null, i.valueLast4, i.documentId, i.status, i.rejectionReason, i.verifiedBy,
                i.verifiedAt, i.version)).toList();
        return new ChecklistView(applicationId, a.status(), a.preboardingStatus(), ready(applicationId), items);
    }

    private String currentPreboardingStatus(UUID applicationId) {
        return applications.facts(applicationId).orElseThrow().preboardingStatus();
    }

    private void setStatus(UUID itemId, String status, String reason, boolean verified) {
        db.jdbc().sql("""
                        update rec.preboarding_item
                           set status = :s, rejection_reason = :r,
                               verified_by = case when :v then cast(:u as uuid) else null end,
                               verified_at = case when :v then now() else null end, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("r", reason).param("v", verified).param("u", user())
                .param("t", tenant()).param("id", itemId).update();
    }

    /** The application, 404 when unknown or outside the caller's scope for {@code permission}. */
    ApplicationFacts application(UUID applicationId, String permission) {
        ApplicationFacts a = applications.facts(applicationId)
                .orElseThrow(() -> ApiException.notFound("Application", applicationId));
        if (!authz.can(permission, new AuthorizationTarget.OrgUnit(a.orgUnitId()))) {
            throw ApiException.notFound("Application", applicationId);
        }
        return a;
    }

    private ItemRow item(UUID applicationId, String itemCode) {
        return db.jdbc().sql(ITEM_SQL + " where i.tenant_id = :t and i.application_id = :a and i.item_type_code = :c")
                .param("t", tenant()).param("a", applicationId).param("c", itemCode).query(ItemRow::map).optional()
                .orElseThrow(() -> ApiException.notFound("Pre-boarding item", itemCode));
    }

    private ItemRow itemById(UUID itemId) {
        return db.jdbc().sql(ITEM_SQL + " where i.tenant_id = :t and i.id = :id")
                .param("t", tenant()).param("id", itemId).query(ItemRow::map).optional()
                .orElseThrow(() -> ApiException.notFound("Pre-boarding item", itemId));
    }

    private void ensureDefaults() {
        Long n = db.jdbc().sql("select count(*) from rec.preboarding_item_type where tenant_id = :t")
                .param("t", tenant()).query(Long.class).single();
        if (n > 0) {
            return;
        }
        for (ItemType d : PreboardingRules.defaults()) {
            db.jdbc().sql("""
                            insert into rec.preboarding_item_type (tenant_id, code, name_vi, name_en, value_kind,
                                   handoff_group, requires_document, is_mandatory, is_sensitive, is_enabled,
                                   legal_basis_note, sort_order, created_by, updated_by)
                            values (:t, :c, :nv, :ne, :k, :g, :d, :m, :s, :e, :l, :o, :u, :u)
                            on conflict (tenant_id, code) do nothing""")
                    .param("t", tenant()).param("c", d.code()).param("nv", d.nameVi()).param("ne", d.nameEn())
                    .param("k", d.valueKind()).param("g", d.handoffGroup()).param("d", d.requiresDocument())
                    .param("m", d.mandatory()).param("s", d.sensitive()).param("e", d.enabled())
                    .param("l", d.legalBasisNote()).param("o", d.sortOrder()).param("u", user()).update();
        }
    }

    static String column(String itemCode) {
        return "preboarding_item.value_enc:" + itemCode;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    static final String ITEM_SQL = """
            select i.id, i.application_id, i.item_type_code, coalesce(ty.name_vi, i.item_type_code), ty.name_en,
                   coalesce(ty.value_kind, 'TEXT'), coalesce(ty.handoff_group, 'DOCUMENTS'),
                   coalesce(ty.requires_document, false), i.is_mandatory, i.is_sensitive, i.value_enc,
                   i.value_last4, i.document_id, i.status, i.rejection_reason, i.verified_by, i.verified_at,
                   i.version
              from rec.preboarding_item i
              left join rec.preboarding_item_type ty on ty.tenant_id = i.tenant_id and ty.code = i.item_type_code
            """;

    /** One item row joined with its definition. */
    record ItemRow(UUID id, UUID applicationId, String itemTypeCode, String nameVi, String nameEn, String valueKind,
            String handoffGroup, boolean requiresDocument, boolean mandatory, boolean sensitive, byte[] valueEnc,
            String valueLast4, UUID documentId, String status, String rejectionReason, UUID verifiedBy,
            Instant verifiedAt, int version) {

        static ItemRow map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
            return new ItemRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                    rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBoolean(8),
                    rs.getBoolean(9), rs.getBoolean(10), rs.getBytes(11), rs.getString(12),
                    rs.getObject(13, UUID.class), rs.getString(14), rs.getString(15), rs.getObject(16, UUID.class),
                    rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant(), rs.getInt(18));
        }
    }
}
