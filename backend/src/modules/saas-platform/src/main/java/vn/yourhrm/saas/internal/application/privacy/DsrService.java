package vn.yourhrm.saas.internal.application.privacy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.DataSubjectRequestOpened;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.infra.SaasOutbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.DsrStore;
import vn.yourhrm.saas.internal.infra.privacy.DsrStore.DsrRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectDirectory;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Data subject requests (process P12, BR-SAAS-081, US-SAAS-042/043): intake from ESS or by the DPO, identity
 * verification, a deadline from the legal parameter {@value PrivacyKeys#DSR_RESPONSE_DAYS} ({@code [verify-legal]},
 * BRD Q5) with a "due soon" flag ({@value PrivacyKeys#DSR_REMINDER_DAYS}), approval by the DPO, which publishes
 * {@code saas.DataSubjectRequestOpened} and fans out to every module's {@link DataSubjectRequestHandler} through the
 * bus ({@link DsrFanoutConsumer}, outcome per module in {@code fanout_status}), the one-click export archive of every
 * module's part, and completion with evidence.
 *
 * <p>Status: RECEIVED (logged, identity not yet verified) → VERIFYING (identity verified, awaiting the DPO's
 * decision; an ESS request is verified by the signed-in session) → APPROVED (fanned out) → IN_PROGRESS (first module
 * answered) → COMPLETED (evidence recorded), or REJECTED at any open step.
 */
@Service
public class DsrService {

    static final Set<String> TYPES = Set.of("ACCESS", "RECTIFY", "ERASE", "RESTRICT", "OBJECT", "PORTABILITY",
            "WITHDRAW_CONSENT");
    static final Set<String> EXPORT_TYPES = Set.of("ACCESS", "PORTABILITY");
    static final Set<String> DPO_CHANNELS = Set.of("DPO", "EMAIL", "PAPER");
    static final String PENDING = "PENDING";
    static final String FAILED = "FAILED";
    /** The request type needs work in the module's own screens (rectify, restrict, object). */
    static final String MANUAL = "MANUAL";
    static final Set<String> TERMINAL = Set.of(DataSubjectRequestHandler.DONE, DataSubjectRequestHandler.RETAINED_LEGAL,
            DataSubjectRequestHandler.REFUSED, DataSubjectRequestHandler.NOT_APPLICABLE, MANUAL);

    public record OpenRequest(String subjectType, UUID subjectId, String requestType, String channel,
            String purposeCode, String description, Instant receivedAt) {
    }

    public record SelfRequest(String requestType, String purposeCode, String description) {
    }

    public record Decision(String note) {
    }

    public record Verification(String method) {
    }

    /** Completion evidence: a note, optional Core document, optional extra references. */
    public record Completion(String note, UUID documentId, List<String> references) {
    }

    public record DsrView(DsrRow request, boolean overdue, boolean dueSoon, boolean handlersFinished,
            List<String> legalHolds) {
    }

    public record ExportLink(URI url, String objectKey, String sha256) {
    }

    private final DsrStore store;
    private final SaasOutbox outbox;
    private final ConsentService consents;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<DataSubjectDirectory> directory;
    private final ObjectProvider<DataSubjectRequestHandler> handlers;
    private final ObjectProvider<ObjectStorage> storage;
    private final JsonMapper json;
    private final BusinessClock clock;

    public DsrService(DsrStore store, SaasOutbox outbox, ConsentService consents,
            ObjectProvider<LegalParameters> legal, ObjectProvider<DataSubjectDirectory> directory,
            ObjectProvider<DataSubjectRequestHandler> handlers, ObjectProvider<ObjectStorage> storage, JsonMapper json,
            BusinessClock clock) {
        this.store = store;
        this.outbox = outbox;
        this.consents = consents;
        this.legal = legal;
        this.directory = directory;
        this.handlers = handlers;
        this.storage = storage;
        this.json = json;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ================================================================================================== intake

    @SaasTransactional
    public DsrView open(OpenRequest r) {
        if (r == null || r.subjectId() == null) {
            throw ApiException.unprocessable("subject-required", "subjectType and subjectId are required");
        }
        String st = r.subjectType() == null ? ConsentChecks.PERSON : r.subjectType();
        String channel = r.channel() == null ? "DPO" : r.channel();
        if (!DPO_CHANNELS.contains(channel)) {
            throw ApiException.unprocessable("invalid-channel", "channel is one of " + DPO_CHANNELS);
        }
        requireSubject(st, r.subjectId());
        Instant received = r.receivedAt() == null ? clock.now() : r.receivedAt();
        if (received.isAfter(clock.now())) {
            throw ApiException.unprocessable("received-in-future", "receivedAt cannot be in the future");
        }
        return insert(st, r.subjectId(), r.requestType(), channel, r.purposeCode(), r.description(), received,
                "RECEIVED", null, null);
    }

    /** ESS: a request about oneself; the signed-in session is the identity verification. */
    @SaasTransactional
    public DsrView openSelf(UUID personId, SelfRequest r) {
        if (r == null) {
            throw ApiException.unprocessable("request-type-required", "requestType is required");
        }
        return insert(ConsentChecks.PERSON, personId, r.requestType(), "ESS", r.purposeCode(), r.description(),
                clock.now(), "VERIFYING", "AUTHENTICATED_SESSION", user());
    }

    private DsrView insert(String subjectType, UUID subjectId, String type, String channel, String purpose,
            String description, Instant received, String status, String method, UUID verifiedBy) {
        if (type == null || !TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-request-type", "requestType is one of " + TYPES);
        }
        if (purpose != null && !"WITHDRAW_CONSENT".equals(type)) {
            throw ApiException.unprocessable("purpose-only-for-withdrawal",
                    "purposeCode applies to WITHDRAW_CONSENT requests only");
        }
        LocalDate day = LocalDate.ofInstant(received, BusinessClock.VIETNAM);
        LegalParameters.Value days = param(PrivacyKeys.DSR_RESPONSE_DAYS, day)
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                        "Legal parameter " + PrivacyKeys.DSR_RESPONSE_DAYS + " is not defined",
                        Map.of("key", PrivacyKeys.DSR_RESPONSE_DAYS)));
        Instant due = received.plus(Duration.ofDays(days.asInt()));
        UUID id = store.insert(tenant(), subjectType, subjectId, type, channel, purpose, description, received, due,
                days.asInt(), days.packVersion(), status, method, verifiedBy, user());
        return view(store.find(tenant(), id).orElseThrow());
    }

    private Optional<LegalParameters.Value> param(String key, LocalDate day) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty() : lp.value(key, Scope.tenant(), day);
    }

    // ================================================================================================== decisions

    @SaasTransactional
    public DsrView verify(UUID id, Verification v) {
        DsrRow r = locked(id);
        if (!"RECEIVED".equals(r.status())) {
            throw ApiException.conflict("invalid-status", "Only a RECEIVED request is verified (now " + r.status() + ")");
        }
        if (v == null || v.method() == null || v.method().isBlank()) {
            throw ApiException.unprocessable("method-required", "The verification method is required");
        }
        store.verify(tenant(), id, v.method(), user());
        return view(store.find(tenant(), id).orElseThrow());
    }

    /**
     * Approval by the DPO: fans the request out ({@code saas.DataSubjectRequestOpened}). ACCESS / PORTABILITY ask
     * every handler for its export part, ERASE for an erasure; RECTIFY / RESTRICT / OBJECT are MANUAL in each module;
     * WITHDRAW_CONSENT is done here at once (the consent registry is SaaS's own).
     */
    @SaasTransactional
    public DsrView approve(UUID id, Decision d) {
        DsrRow r = locked(id);
        if (!"VERIFYING".equals(r.status())) {
            throw ApiException.conflict("invalid-status",
                    "Only a request whose identity was verified can be approved (now " + r.status() + ")");
        }
        Map<String, Object> fanout = new TreeMap<>();
        List<String> modules = new ArrayList<>();
        if ("WITHDRAW_CONSENT".equals(r.requestType())) {
            List<String> withdrawn = consents.withdrawAll(r.subjectType(), r.subjectId(), r.purposeCode(), "DPO");
            fanout.put("saas", Map.of("status", DataSubjectRequestHandler.DONE, "withdrawn", withdrawn,
                    "at", clock.now().toString()));
        } else {
            boolean automatic = EXPORT_TYPES.contains(r.requestType()) || "ERASE".equals(r.requestType());
            for (DataSubjectRequestHandler h : handlers(r.subjectType())) {
                modules.add(h.module());
                fanout.put(h.module(), Map.of("status", automatic ? PENDING : MANUAL));
            }
        }
        UUID eventId = outbox.publish(new DataSubjectRequestOpened(tenant(), id, r.subjectType(), r.subjectId(),
                r.requestType(), r.dueAt(), modules));
        store.decide(tenant(), id, "APPROVED", d == null ? null : d.note(), user(), json.writeValueAsString(fanout),
                eventId);
        return view(store.find(tenant(), id).orElseThrow());
    }

    @SaasTransactional
    public DsrView reject(UUID id, Decision d) {
        DsrRow r = locked(id);
        if (!Set.of("RECEIVED", "VERIFYING").contains(r.status())) {
            throw ApiException.conflict("invalid-status", "Only an undecided request can be rejected");
        }
        if (d == null || d.note() == null || d.note().isBlank()) {
            throw ApiException.unprocessable("reason-required", "A rejection states its reason");
        }
        store.decide(tenant(), id, "REJECTED", d.note(), user(), r.fanoutStatus(), null);
        return view(store.find(tenant(), id).orElseThrow());
    }

    /** Completion with evidence; every module must have answered (no PENDING / FAILED entry). */
    @SaasTransactional
    public DsrView complete(UUID id, Completion c) {
        DsrRow r = locked(id);
        if (!Set.of("APPROVED", "IN_PROGRESS").contains(r.status())) {
            throw ApiException.conflict("invalid-status", "Only an approved request is completed");
        }
        if (!finished(r)) {
            throw new ApiException(HttpStatus.CONFLICT, "handlers-pending", "Some modules have not answered yet",
                    Map.of("fanoutStatus", r.fanoutStatus()));
        }
        if (c == null || c.note() == null || c.note().isBlank()) {
            throw ApiException.unprocessable("evidence-required", "Completion needs an evidence note");
        }
        List<Object> evidence = new ArrayList<>(list(r.evidence()));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "COMPLETION");
        entry.put("note", c.note());
        entry.put("at", clock.now().toString());
        entry.put("by", String.valueOf(user()));
        if (c.references() != null && !c.references().isEmpty()) {
            entry.put("references", c.references());
        }
        if (r.exportObjectKey() != null) {
            entry.put("exportArchive", r.exportObjectKey());
            entry.put("exportSha256", r.exportSha256());
        }
        entry.put("fanoutStatus", json.readTree(r.fanoutStatus()));
        evidence.add(entry);
        store.complete(tenant(), id, json.writeValueAsString(evidence), c.documentId(), user());
        return view(store.find(tenant(), id).orElseThrow());
    }

    private DsrRow locked(UUID id) {
        return store.findForUpdate(tenant(), id).orElseThrow(() -> ApiException.notFound("Data subject request", id));
    }

    // ===================================================================================================== reads

    @SaasTransactional(readOnly = true)
    public List<DsrView> list(String status, UUID subjectId, Integer limit) {
        return store.list(tenant(), status, subjectId, limit == null ? 200 : Math.min(Math.max(limit, 1), 1000))
                .stream().map(this::view).toList();
    }

    @SaasTransactional(readOnly = true)
    public DsrView get(UUID id) {
        return view(store.find(tenant(), id).orElseThrow(() -> ApiException.notFound("Data subject request", id)));
    }

    /** ESS: only the caller's own requests. */
    @SaasTransactional(readOnly = true)
    public List<DsrView> ofSubject(UUID personId) {
        return store.list(tenant(), null, personId, 200).stream().map(this::view).toList();
    }

    @SaasTransactional(readOnly = true)
    public ExportLink exportLink(UUID id) {
        return link(store.find(tenant(), id).orElseThrow(() -> ApiException.notFound("Data subject request", id)));
    }

    /**
     * The subject's own archive (ESS, US-SAAS-041/043): only for a request about the signed-in person, once the DPO
     * completed it; someone else's request answers 404 like an unknown one.
     */
    @SaasTransactional(readOnly = true)
    public ExportLink exportLinkForSelf(UUID id) {
        UUID me = selfPerson();
        DsrRow r = store.find(tenant(), id)
                .filter(x -> ConsentChecks.PERSON.equals(x.subjectType()) && me.equals(x.subjectId()))
                .orElseThrow(() -> ApiException.notFound("Data subject request", id));
        if (!"COMPLETED".equals(r.status())) {
            throw ApiException.conflict("export-not-released",
                    "The export is released to you once the request is completed (now " + r.status() + ")");
        }
        return link(r);
    }

    /**
     * Runs the modules whose part FAILED again (US-SAAS-043): announces the request once more, and the fan-out calls
     * only the PENDING / FAILED handlers (DONE parts are never repeated). Useful once the bus parked the delivery
     * DEAD after its retries.
     */
    @SaasTransactional
    public DsrView retryFailed(UUID id) {
        DsrRow r = locked(id);
        if (!Set.of("APPROVED", "IN_PROGRESS").contains(r.status())) {
            throw ApiException.conflict("invalid-status",
                    "Only an approved request in progress can be retried (now " + r.status() + ")");
        }
        List<String> failed = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : json.readTree(r.fanoutStatus()).properties()) {
            if (FAILED.equals(e.getValue().path("status").asString(""))) {
                failed.add(e.getKey());
            }
        }
        if (failed.isEmpty()) {
            throw ApiException.conflict("nothing-to-retry", "No module of this request has failed");
        }
        outbox.publish(new DataSubjectRequestOpened(tenant(), id, r.subjectType(), r.subjectId(), r.requestType(),
                r.dueAt(), failed));
        return view(store.find(tenant(), id).orElseThrow());
    }

    private ExportLink link(DsrRow r) {
        UUID id = r.id();
        if (r.exportObjectKey() == null) {
            throw ApiException.conflict("export-not-ready", "The export archive is not assembled yet");
        }
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw ApiException.conflict("object-storage-missing", "Object storage is not configured");
        }
        URI url = s.signedDownloadUrl(tenant(), r.exportObjectKey(), "dsr-" + id + ".zip", "application/zip",
                Duration.ofMinutes(5));
        return new ExportLink(url, r.exportObjectKey(), r.exportSha256());
    }

    private DsrView view(DsrRow r) {
        boolean open = !Set.of("COMPLETED", "REJECTED").contains(r.status());
        Instant now = clock.now();
        boolean overdue = open && now.isAfter(r.dueAt());
        boolean dueSoon = false;
        if (open && !overdue) {
            Optional<LegalParameters.Value> remind = param(PrivacyKeys.DSR_REMINDER_DAYS, clock.today());
            dueSoon = remind.isPresent() && !now.isBefore(r.dueAt().minus(Duration.ofDays(remind.get().asInt())));
        }
        List<String> holds = new ArrayList<>();
        JsonNode f = json.readTree(r.fanoutStatus());
        for (Map.Entry<String, JsonNode> e : f.properties()) {
            String s = e.getValue().path("status").asString("");
            if (DataSubjectRequestHandler.RETAINED_LEGAL.equals(s) || DataSubjectRequestHandler.REFUSED.equals(s)) {
                holds.add(e.getKey() + ": " + s + " " + e.getValue().path("reason").asString("")
                        + (e.getValue().hasNonNull("retainedUntil")
                                ? " (until " + e.getValue().path("retainedUntil").asString() + ")" : ""));
            }
        }
        return new DsrView(r, overdue, dueSoon, finished(r), holds);
    }

    private boolean finished(DsrRow r) {
        JsonNode f = json.readTree(r.fanoutStatus());
        for (Map.Entry<String, JsonNode> e : f.properties()) {
            if (!TERMINAL.contains(e.getValue().path("status").asString(""))) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(String jsonText) {
        return jsonText == null ? List.of() : json.readValue(jsonText, List.class);
    }

    // ==================================================================================== fan-out (bus consumer)

    List<DataSubjectRequestHandler> handlers(String subjectType) {
        return handlers.orderedStream().filter(h -> h.subjectTypes().contains(subjectType)).toList();
    }

    Optional<DataSubjectRequestHandler> handler(String module) {
        return handlers.orderedStream().filter(h -> h.module().equals(module)).findFirst();
    }

    /** The request as the fan-out consumer sees it (no user bound). */
    @SaasTransactional(readOnly = true)
    public Optional<DsrRow> forFanout(UUID id) {
        return store.find(tenant(), id);
    }

    @SaasTransactional
    public void recordOutcome(UUID id, String module, Map<String, Object> entry) {
        store.fanout(tenant(), id, module, json.writeValueAsString(entry));
    }

    /**
     * Stores one module's export part as {@code <tenant>/privacy/dsr/<id>/<module>.json}; returns its key and sha256.
     * The part holds the subject's decrypted identifiers: it goes to the KMS-encrypted object store only, never into
     * an event, a job or a log.
     */
    Map<String, Object> storePart(UUID id, String module, DataSubjectRequestHandler.ExportPart part) {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new IllegalStateException("No object storage configured for DSR export parts");
        }
        byte[] bytes = json.writeValueAsString(part).getBytes(StandardCharsets.UTF_8);
        String key = tenant() + "/privacy/dsr/" + id + "/" + module + ".json";
        s.put(tenant(), key, "application/json", bytes, false);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("status", part.status() == null ? DataSubjectRequestHandler.DONE : part.status());
        entry.put("objectKey", key);
        entry.put("sha256", sha256(bytes));
        entry.put("sections", part.data() == null ? 0 : part.data().size());
        if (part.documentId() != null) {
            entry.put("documentId", part.documentId().toString());
        }
        if (part.warnings() != null && !part.warnings().isEmpty()) {
            entry.put("warnings", part.warnings());
        }
        entry.put("at", clock.now().toString());
        return entry;
    }

    /**
     * One click: once every module answered an export request, the parts are zipped with a manifest into
     * {@code <tenant>/privacy/dsr/<id>/export.zip}. Idempotent (an existing archive is kept).
     */
    @SaasTransactional
    public boolean assembleArchive(UUID id) {
        DsrRow r = store.findForUpdate(tenant(), id).orElseThrow();
        if (r.exportObjectKey() != null || !EXPORT_TYPES.contains(r.requestType()) || !finished(r)) {
            return false;
        }
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            return false;
        }
        JsonNode f = json.readTree(r.fanoutStatus());
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("requestId", id.toString());
        manifest.put("requestType", r.requestType());
        manifest.put("subjectType", r.subjectType());
        manifest.put("subjectId", r.subjectId().toString());
        manifest.put("generatedAt", clock.now().toString());
        Map<String, Object> parts = new TreeMap<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, JsonNode> e : f.properties()) {
                String key = e.getValue().path("objectKey").asString(null);
                parts.put(e.getKey(), Map.of("status", e.getValue().path("status").asString(""),
                        "sha256", e.getValue().path("sha256").asString("")));
                if (key != null) {
                    zip.putNextEntry(new ZipEntry(e.getKey() + ".json"));
                    zip.write(s.get(tenant(), key));
                    zip.closeEntry();
                }
            }
            manifest.put("modules", parts);
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(json.writeValueAsString(manifest).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        byte[] bytes = out.toByteArray();
        String key = tenant() + "/privacy/dsr/" + id + "/export.zip";
        s.put(tenant(), key, "application/zip", bytes, false);
        store.exportArchive(tenant(), id, key, sha256(bytes));
        return true;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The signed-in ESS user's own person (SELF scope of {@code saas.privacy_self.update}); 404 when not linked. */
    public UUID selfPerson() {
        DataSubjectDirectory dir = directory.getIfAvailable();
        return (dir == null ? Optional.<UUID>empty() : dir.selfPersonId(SaasPermissions.PRIVACY_SELF))
                .orElseThrow(() -> ApiException.notFound("Employee record of the current user", "me"));
    }

    /** 404 unless the subject exists in the tenant (asked of People). */
    public void requireSubject(String subjectType, UUID subjectId) {
        DataSubjectDirectory dir = directory.getIfAvailable();
        if (subjectType == null || subjectId == null || dir == null || !dir.exists(subjectType, subjectId)) {
            throw ApiException.notFound("Data subject", subjectId);
        }
    }
}
