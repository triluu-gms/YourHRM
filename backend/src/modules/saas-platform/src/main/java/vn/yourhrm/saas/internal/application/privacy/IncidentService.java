package vn.yourhrm.saas.internal.application.privacy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.privacy.PlatformPrivacyStore;
import vn.yourhrm.saas.internal.infra.privacy.PlatformPrivacyStore.AffectedTenant;
import vn.yourhrm.saas.internal.infra.privacy.PlatformPrivacyStore.IncidentRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The vendor's breach-incident register (BR-SAAS-084, US-SAAS-045; PDPL 2025 / Decree 13/2023 Art. 23
 * {@code [verify-legal]}), operator back-office, role {@code SECURITY_OFFICER}: severity, affected tenants, data
 * categories, a timeline and evidence; the authority deadline ({@value PrivacyKeys#BREACH_AUTHORITY_HOURS} hours from
 * detection, the 72 h countdown) and the tenant notice target ({@value PrivacyKeys#BREACH_TENANT_HOURS} hours from
 * confirmation), both from the Legal Parameter Service; a notification checklist; rendered notice templates for the
 * tenants and the authority (A05); and the per-tenant notification record, which the tenant sees through
 * {@code security_incident_tenant}. Every step is written to {@code saas.platform_audit_event}.
 */
@Service
public class IncidentService {

    static final Set<String> SEVERITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    static final List<String> CHECKLIST = List.of("CONTAIN", "ASSESS_IMPACT", "NOTIFY_TENANTS", "NOTIFY_AUTHORITY_A05",
            "NOTIFY_SUBJECTS_IF_REQUIRED", "EVIDENCE_PRESERVED", "POST_INCIDENT_REVIEW");
    static final UUID GLOBAL_TENANT = new UUID(0, 0);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    public record ReportIncident(String title, String description, String severity, Boolean personalDataBreach,
            List<String> dataCategories, Integer affectedSubjectsEstimate, Instant detectedAt, List<UUID> tenantIds) {
    }

    public record Transition(String action, String note, String authorityReference) {
    }

    public record Note(String note, String reference) {
    }

    public record Notify(UUID tenantId, String channel) {
    }

    public record Countdown(Instant authorityNoticeDueAt, long authorityHoursLeft, boolean authorityOverdue,
            Instant tenantNoticeDueAt, Long tenantHoursLeft) {
    }

    public record IncidentView(IncidentRow incident, List<AffectedTenant> tenants, Countdown countdown) {
    }

    public record Templates(String tenantNoticeVi, String tenantNoticeEn, String authorityNoticeVi) {
    }

    private final PlatformPrivacyStore store;
    private final ObjectProvider<LegalParameters> legal;
    private final JsonMapper json;
    private final BusinessClock clock;

    public IncidentService(PlatformPrivacyStore store, ObjectProvider<LegalParameters> legal, JsonMapper json,
            BusinessClock clock) {
        this.store = store;
        this.legal = legal;
        this.json = json;
        this.clock = clock;
    }

    private static UUID operator() {
        return PlatformContext.operatorId();
    }

    /** A platform-wide legal value: the pack value, read under the sentinel tenant (no tenant override applies). */
    private LegalParameters.Value hours(String key, Instant at) {
        LegalParameters lp = legal.getIfAvailable();
        LocalDate day = LocalDate.ofInstant(at, BusinessClock.VIETNAM);
        java.util.Optional<LegalParameters.Value> v = lp == null ? java.util.Optional.empty()
                : TenantContext.isBound() ? lp.value(key, Scope.tenant(), day)
                : ScopedGlobal.call(() -> lp.value(key, Scope.tenant(), day));
        return v.orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                "Legal parameter " + key + " is not defined", Map.of("key", key)));
    }

    /** Binds the sentinel tenant for a legal-parameter read. */
    static final class ScopedGlobal {
        static <T> T call(java.util.concurrent.Callable<T> op) {
            try {
                return TenantContext.callWith(new TenantContext(GLOBAL_TENANT, null, null, "breach-deadline", null), op);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ======================================================================================================= read

    @PlatformTransactional(readOnly = true)
    public List<IncidentView> list() {
        return store.incidents().stream().map(i -> view(i, store.affected(i.id()))).toList();
    }

    @PlatformTransactional(readOnly = true)
    public IncidentView get(UUID id) {
        IncidentRow i = store.incident(id).orElseThrow(() -> ApiException.notFound("Security incident", id));
        return view(i, store.affected(id));
    }

    private IncidentView view(IncidentRow i, List<AffectedTenant> tenants) {
        Instant now = clock.now();
        long left = Duration.between(now, i.authorityNoticeDueAt()).toHours();
        boolean overdue = i.authorityNotifiedAt() == null && now.isAfter(i.authorityNoticeDueAt())
                && i.personalDataBreach() && !"NOT_A_BREACH".equals(i.status());
        Long tenantLeft = i.tenantNoticeDueAt() == null ? null : Duration.between(now, i.tenantNoticeDueAt()).toHours();
        return new IncidentView(i, tenants, new Countdown(i.authorityNoticeDueAt(), left, overdue,
                i.tenantNoticeDueAt(), tenantLeft));
    }

    // ====================================================================================================== write

    @PlatformTransactional
    public IncidentView report(ReportIncident r) {
        if (r == null || r.title() == null || r.title().isBlank() || r.severity() == null
                || !SEVERITIES.contains(r.severity())) {
            throw ApiException.unprocessable("incident-incomplete", "title and severity " + SEVERITIES + " are required");
        }
        Instant detected = r.detectedAt() == null ? clock.now() : r.detectedAt();
        LegalParameters.Value h = hours(PrivacyKeys.BREACH_AUTHORITY_HOURS, detected);
        Map<String, Object> checklist = new LinkedHashMap<>();
        CHECKLIST.forEach(c -> checklist.put(c, null));
        List<Map<String, Object>> timeline = List.of(entry("DETECTED", "Incident registered", null));
        UUID id = store.insertIncident(r.title(), r.description(), r.severity(), r.personalDataBreach() == null
                        || r.personalDataBreach(), r.dataCategories() == null ? List.of() : r.dataCategories(),
                r.affectedSubjectsEstimate(), detected, detected.plus(Duration.ofHours(h.asInt())), h.packVersion(),
                json.writeValueAsString(checklist), json.writeValueAsString(timeline), operator());
        store.audit(operator(), null, "privacy.IncidentReported", json.writeValueAsString(Map.of("incidentId",
                id.toString(), "severity", r.severity())));
        if (r.tenantIds() != null) {
            IncidentRow i = store.incident(id).orElseThrow();
            for (UUID t : r.tenantIds()) {
                addTenant(i, t);
            }
        }
        return get(id);
    }

    @PlatformTransactional
    public IncidentView addTenants(UUID id, List<UUID> tenantIds) {
        IncidentRow i = locked(id);
        for (UUID t : tenantIds == null ? List.<UUID>of() : tenantIds) {
            addTenant(i, t);
        }
        return get(id);
    }

    private void addTenant(IncidentRow i, UUID tenant) {
        if (!store.tenantExists(tenant)) {
            throw ApiException.notFound("Tenant", tenant);
        }
        store.addAffectedTenant(i.id(), tenant, summary(i), i.tenantNoticeDueAt());
        store.audit(operator(), tenant, "privacy.IncidentTenantAffected",
                json.writeValueAsString(Map.of("incidentId", i.id().toString())));
    }

    /** What the tenant may see: no description, only the facts of its notification. */
    private String summary(IncidentRow i) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("title", i.title());
        s.put("severity", i.severity());
        s.put("status", i.status());
        s.put("dataCategories", i.dataCategories());
        s.put("detectedAt", String.valueOf(i.detectedAt()));
        s.put("confirmedAt", i.confirmedAt() == null ? null : i.confirmedAt().toString());
        s.put("containedAt", i.containedAt() == null ? null : i.containedAt().toString());
        return json.writeValueAsString(s);
    }

    /** CONFIRM, CONTAIN, CLOSE, NOT_A_BREACH or AUTHORITY_NOTIFIED. */
    @PlatformTransactional
    public IncidentView transition(UUID id, Transition t) {
        IncidentRow i = locked(id);
        if (t == null || t.action() == null) {
            throw ApiException.unprocessable("action-required", "action is required");
        }
        Instant now = clock.now();
        String status = i.status();
        Instant confirmed = i.confirmedAt();
        Instant contained = i.containedAt();
        Instant closed = i.closedAt();
        Instant tenantDue = i.tenantNoticeDueAt();
        Instant authorityNotified = i.authorityNotifiedAt();
        String ref = i.authorityReference();
        Map<String, Object> checklist = map(i.checklist());
        switch (t.action()) {
            case "CONFIRM" -> {
                requireStatus(i, "DETECTED");
                status = "CONFIRMED";
                confirmed = now;
                tenantDue = now.plus(Duration.ofHours(hours(PrivacyKeys.BREACH_TENANT_HOURS, now).asInt()));
            }
            case "CONTAIN" -> {
                requireStatus(i, "DETECTED", "CONFIRMED");
                status = "CONTAINED";
                contained = now;
                checklist.put("CONTAIN", now.toString());
            }
            case "CLOSE" -> {
                requireStatus(i, "CONFIRMED", "CONTAINED");
                if (i.personalDataBreach() && i.authorityNotifiedAt() == null) {
                    throw ApiException.conflict("authority-not-notified",
                            "A personal-data breach is closed only after the authority notice is recorded");
                }
                status = "CLOSED";
                closed = now;
            }
            case "NOT_A_BREACH" -> {
                requireStatus(i, "DETECTED");
                status = "NOT_A_BREACH";
                closed = now;
            }
            case "AUTHORITY_NOTIFIED" -> {
                if (t.authorityReference() == null || t.authorityReference().isBlank()) {
                    throw ApiException.unprocessable("reference-required",
                            "The authority's receipt / reference is the evidence of the notice");
                }
                authorityNotified = now;
                ref = t.authorityReference();
                checklist.put("NOTIFY_AUTHORITY_A05", now.toString());
            }
            default -> throw ApiException.unprocessable("invalid-action",
                    "action is CONFIRM, CONTAIN, CLOSE, NOT_A_BREACH or AUTHORITY_NOTIFIED");
        }
        List<Object> timeline = listOf(i.timeline());
        timeline.add(entry(t.action(), t.note(), t.authorityReference()));
        IncidentRow updated = new IncidentRow(i.id(), i.title(), i.description(), i.severity(), status,
                i.personalDataBreach(), i.dataCategories(), i.affectedSubjectsEstimate(), i.detectedAt(), confirmed,
                contained, closed, tenantDue, i.authorityNoticeDueAt(), authorityNotified, ref,
                json.writeValueAsString(checklist), i.evidence(), json.writeValueAsString(timeline), i.reportedBy(),
                i.version());
        store.updateIncident(updated);
        store.refreshAffected(id, summary(updated), tenantDue);
        store.audit(operator(), null, "privacy.Incident" + t.action(),
                json.writeValueAsString(Map.of("incidentId", id.toString(), "status", status)));
        return get(id);
    }

    /** Timeline note, evidence reference, or a checklist item done ({@code reference} = item code). */
    @PlatformTransactional
    public IncidentView note(UUID id, String kind, Note n) {
        IncidentRow i = locked(id);
        if (n == null || (n.note() == null && n.reference() == null)) {
            throw ApiException.unprocessable("note-required", "note or reference is required");
        }
        String timeline = i.timeline();
        String evidence = i.evidence();
        String checklist = i.checklist();
        switch (kind) {
            case "timeline" -> {
                List<Object> t = listOf(i.timeline());
                t.add(entry("NOTE", n.note(), n.reference()));
                timeline = json.writeValueAsString(t);
            }
            case "evidence" -> {
                List<Object> e = listOf(i.evidence());
                e.add(entry("EVIDENCE", n.note(), n.reference()));
                evidence = json.writeValueAsString(e);
            }
            case "checklist" -> {
                Map<String, Object> c = map(i.checklist());
                if (!c.containsKey(n.reference())) {
                    throw ApiException.unprocessable("unknown-checklist-item", "Items: " + c.keySet());
                }
                c.put(n.reference(), clock.now().toString());
                checklist = json.writeValueAsString(c);
            }
            default -> throw ApiException.notFound("Incident list", kind);
        }
        store.updateIncident(new IncidentRow(i.id(), i.title(), i.description(), i.severity(), i.status(),
                i.personalDataBreach(), i.dataCategories(), i.affectedSubjectsEstimate(), i.detectedAt(),
                i.confirmedAt(), i.containedAt(), i.closedAt(), i.tenantNoticeDueAt(), i.authorityNoticeDueAt(),
                i.authorityNotifiedAt(), i.authorityReference(), checklist, evidence, timeline, i.reportedBy(),
                i.version()));
        store.audit(operator(), null, "privacy.Incident." + kind, json.writeValueAsString(Map.of("incidentId",
                id.toString())));
        return get(id);
    }

    /** Records that a tenant was notified, with the rendered notice kept as evidence. */
    @PlatformTransactional
    public IncidentView notifyTenant(UUID id, Notify n) {
        IncidentRow i = locked(id);
        if (n == null || n.tenantId() == null) {
            throw ApiException.unprocessable("tenant-required", "tenantId is required");
        }
        if (i.confirmedAt() == null) {
            throw ApiException.conflict("not-confirmed", "Tenants are notified about a confirmed incident");
        }
        String channel = n.channel() == null ? "EMAIL" : n.channel();
        if (!Set.of("EMAIL", "PHONE", "IN_APP").contains(channel)) {
            throw ApiException.unprocessable("invalid-channel", "channel is EMAIL, PHONE or IN_APP");
        }
        if (store.markNotified(id, n.tenantId(), channel, templates(i).tenantNoticeVi(), operator()) == 0) {
            throw ApiException.notFound("Affected tenant", n.tenantId());
        }
        store.audit(operator(), n.tenantId(), "privacy.IncidentTenantNotified",
                json.writeValueAsString(Map.of("incidentId", id.toString(), "channel", channel)));
        if (store.affected(id).stream().allMatch(a -> a.notifiedAt() != null)) {
            Map<String, Object> c = map(i.checklist());
            c.put("NOTIFY_TENANTS", clock.now().toString());
            store.updateIncident(new IncidentRow(i.id(), i.title(), i.description(), i.severity(), i.status(),
                    i.personalDataBreach(), i.dataCategories(), i.affectedSubjectsEstimate(), i.detectedAt(),
                    i.confirmedAt(), i.containedAt(), i.closedAt(), i.tenantNoticeDueAt(), i.authorityNoticeDueAt(),
                    i.authorityNotifiedAt(), i.authorityReference(), json.writeValueAsString(c), i.evidence(),
                    i.timeline(), i.reportedBy(), i.version()));
        }
        return get(id);
    }

    @PlatformTransactional(readOnly = true)
    public Templates templates(UUID id) {
        return templates(store.incident(id).orElseThrow(() -> ApiException.notFound("Security incident", id)));
    }

    /** Notice templates {@code [verify-legal]} (BRD Q5): content is to be confirmed by the legal consultant. */
    Templates templates(IncidentRow i) {
        String cats = i.dataCategories().isEmpty() ? "(đang xác định)" : String.join(", ", i.dataCategories());
        String est = i.affectedSubjectsEstimate() == null ? "(đang xác định)" : i.affectedSubjectsEstimate().toString();
        String tenantVi = "THÔNG BÁO SỰ CỐ DỮ LIỆU CÁ NHÂN\n"
                + "Sự cố: " + i.title() + " (mức độ " + i.severity() + ")\n"
                + "Phát hiện lúc: " + WHEN.format(i.detectedAt()) + "; xác nhận lúc: "
                + (i.confirmedAt() == null ? "-" : WHEN.format(i.confirmedAt())) + "\n"
                + "Loại dữ liệu bị ảnh hưởng: " + cats + "\nSố chủ thể ước tính: " + est + "\n"
                + "Biện pháp đã thực hiện: " + (i.containedAt() == null ? "đang ngăn chặn" : "đã ngăn chặn lúc "
                        + WHEN.format(i.containedAt())) + "\n"
                + "Với vai trò bên kiểm soát, Quý công ty đánh giá nghĩa vụ thông báo cho cơ quan chức năng và chủ thể "
                + "dữ liệu. Đầu mối liên hệ: bộ phận an ninh thông tin của nhà cung cấp.";
        String tenantEn = "PERSONAL DATA BREACH NOTICE\nIncident: " + i.title() + " (severity " + i.severity() + ")\n"
                + "Detected: " + i.detectedAt() + "; confirmed: " + i.confirmedAt() + "\n"
                + "Data categories: " + cats + "\nEstimated data subjects: " + est + "\n"
                + "As controller, please assess your duty to notify the authority and the data subjects.";
        String authorityVi = "THÔNG BÁO VI PHẠM QUY ĐỊNH VỀ BẢO VỆ DỮ LIỆU CÁ NHÂN\n"
                + "Kính gửi: Cục An ninh mạng và phòng, chống tội phạm sử dụng công nghệ cao (A05) - Bộ Công an\n"
                + "1. Mô tả vi phạm: " + i.title() + "; thời điểm phát hiện " + WHEN.format(i.detectedAt()) + "\n"
                + "2. Loại và số lượng dữ liệu, chủ thể: " + cats + "; ước tính " + est + " chủ thể\n"
                + "3. Hậu quả có thể xảy ra: [điền]\n4. Biện pháp khắc phục: [điền]\n"
                + "5. Đầu mối liên hệ: [điền]\n"
                + "Hạn thông báo: " + WHEN.format(i.authorityNoticeDueAt()) + " [verify-legal]";
        return new Templates(tenantVi, tenantEn, authorityVi);
    }

    private IncidentRow locked(UUID id) {
        return store.incidentForUpdate(id).orElseThrow(() -> ApiException.notFound("Security incident", id));
    }

    private static void requireStatus(IncidentRow i, String... allowed) {
        if (!List.of(allowed).contains(i.status())) {
            throw ApiException.conflict("invalid-status", "Incident is " + i.status());
        }
    }

    private Map<String, Object> entry(String kind, String note, String reference) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("at", clock.now().toString());
        e.put("kind", kind);
        e.put("by", String.valueOf(operator()));
        if (note != null) {
            e.put("note", note);
        }
        if (reference != null) {
            e.put("reference", reference);
        }
        return e;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(String text) {
        return new LinkedHashMap<>((Map<String, Object>) json.readValue(text, Map.class));
    }

    @SuppressWarnings("unchecked")
    private List<Object> listOf(String text) {
        return new ArrayList<>((List<Object>) json.readValue(text, List.class));
    }
}
