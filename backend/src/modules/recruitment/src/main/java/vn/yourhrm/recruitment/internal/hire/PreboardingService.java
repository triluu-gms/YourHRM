package vn.yourhrm.recruitment.internal.hire;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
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
            String legalBasisNote, int sortOrder, int version) {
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

    public PreboardingService(RecDb db, ApplicationLifecycle applications, CandidateCipher cipher, PortalTokens portal,
            AuthorizationService authz, AuditLog audit, JsonMapper json) {
        this.db = db;
        this.applications = applications;
        this.cipher = cipher;
        this.portal = portal;
        this.authz = authz;
        this.audit = audit;
        this.json = json;
    }

    // ------------------------------------------------------------------ checklist configuration

    /** The tenant's checklist; the defaults are created on first use. */
    @RecTransactional
    public List<ItemTypeView> types() {
        ensureDefaults();
        return db.jdbc().sql("""
                        select id, code, name_vi, name_en, value_kind, handoff_group, requires_document, is_mandatory,
                               is_sensitive, is_enabled, legal_basis_note, sort_order, version
                          from rec.preboarding_item_type where tenant_id = :t order by sort_order, code""")
                .param("t", tenant())
                .query((rs, n) -> new ItemTypeView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getBoolean(8),
                        rs.getBoolean(9), rs.getBoolean(10), rs.getString(11), rs.getInt(12), rs.getInt(13)))
                .list();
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
