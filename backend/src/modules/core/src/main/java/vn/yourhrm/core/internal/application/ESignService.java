package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.esign.ESignatureProvider;
import vn.yourhrm.shared.common.esign.ESignatureProvider.SignedDocument;
import vn.yourhrm.shared.common.esign.ESignatureProvider.Signer;
import vn.yourhrm.shared.common.esign.ESignatureProvider.Status;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * E-signature of documents (BR-CORE-103) through the {@link ESignatureProvider} port: the current PDF version of a
 * document the caller may manage is sent to the signers in order; the request is refreshed on demand and by the
 * polling task; when signed, the provider's PDF becomes the document's next version (source SIGNED) and the
 * certificate evidence is stored with the request. End states notify the requester ({@code core.ESignFinished}).
 * Without a provider bean every write answers 503 {@code esign-unavailable}.
 * CORE-INTEGRATE: provider webhooks need a public callback through the SaaS integration hub; polling covers it now.
 */
@Service
public class ESignService {

    private static final Logger log = LoggerFactory.getLogger(ESignService.class);
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final int MAX_SIGNERS = 10;

    public record SignerInput(String name, String email) {
    }

    public record RequestView(UUID id, UUID documentId, int sourceVersionNo, String provider, String status,
            List<Map<String, Object>> signers, String message, Integer signedVersionNo, Map<String, Object> evidence,
            String failureReason, UUID requestedBy, Instant requestedAt, Instant lastCheckedAt, Instant finishedAt) {
    }

    private final JdbcClient jdbc;
    private final DocumentService documents;
    private final ObjectProvider<ESignatureProvider> provider;
    private final AuditWriter audit;
    private final Notifications notifications;
    private final CoreJson json;
    private final TransactionTemplate tx;
    private final CoreUserLifecycleJob tenants;

    public ESignService(JdbcClient jdbc, DocumentService documents, ObjectProvider<ESignatureProvider> provider,
            AuditWriter audit, Notifications notifications, CoreJson json, PlatformTransactionManager txManager,
            CoreUserLifecycleJob tenants) {
        this.jdbc = jdbc;
        this.documents = documents;
        this.provider = provider;
        this.audit = audit;
        this.notifications = notifications;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
        this.tenants = tenants;
    }

    private ESignatureProvider provider() {
        ESignatureProvider p = provider.getIfAvailable();
        if (p == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "esign-unavailable",
                    "No e-signature provider is configured");
        }
        return p;
    }

    @Transactional
    public RequestView send(UUID documentId, List<SignerInput> signers, String message) {
        ESignatureProvider p = provider();
        List<Signer> list = validate(signers);
        DocumentService.SigningSource src = documents.forSigning(documentId);
        if (!"application/pdf".equals(src.contentType())) {
            throw ApiException.unprocessable("esign-pdf-only", "Only a PDF version can be signed");
        }
        boolean open = jdbc.sql("""
                select exists (select 1 from core.esign_request where document_id = :d and status = 'SENT')""")
                .param("d", documentId).query(Boolean.class).single();
        if (open) {
            throw ApiException.conflict("esign-in-progress", "The document already has an open e-signature request");
        }
        UUID tenant = TenantContext.current().tenantId();
        UUID id = vn.yourhrm.shared.common.id.Ids.newId();
        String ref;
        try {
            ref = p.send(new ESignatureProvider.SendRequest(tenant, id, src.title(), src.fileName(), src.content(),
                    list, message));
        } catch (RuntimeException e) {
            log.warn("E-signature provider {} refused document {}: {}", p.code(), documentId, e.toString());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "esign-provider-error",
                    "The e-signature provider did not accept the document");
        }
        List<Map<String, Object>> signerRows = new ArrayList<>();
        for (Signer s : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("order", s.order());
            m.put("name", s.name());
            m.put("email", s.email());
            m.put("status", ESignatureProvider.SENT);
            signerRows.add(m);
        }
        jdbc.sql("""
                insert into core.esign_request (tenant_id, id, document_id, source_version_no, provider, provider_ref,
                       signers, message, requested_by)
                values (:t, :id, :d, :v, :p, :ref, cast(:s as jsonb), :m, :u)""")
                .param("t", tenant).param("id", id).param("d", documentId).param("v", src.versionNo())
                .param("p", p.code()).param("ref", ref).param("s", json.write(signerRows)).param("m", message)
                .param("u", TenantContext.current().userAccountId()).update();
        audit.append(AuditWriter.Event.ofCurrentActor("ESIGN_SEND", "core", "document", documentId,
                src.legalEntityId(), Map.of("requestId", id.toString(), "provider", p.code(),
                        "signers", String.valueOf(list.size()), "versionNo", String.valueOf(src.versionNo())), false));
        return get(id);
    }

    @Transactional(readOnly = true)
    public RequestView view(UUID requestId) {
        RequestView v = get(requestId);
        documents.requireView(v.documentId());
        return v;
    }

    @Transactional(readOnly = true)
    public List<RequestView> forDocument(UUID documentId) {
        documents.requireView(documentId);
        return jdbc.sql(SELECT + " where document_id = :d order by requested_at desc").param("d", documentId)
                .query((rs, n) -> map(rs)).list();
    }

    /** Asks the provider for the state (user action); same as the polling task for one request. */
    @Transactional
    public RequestView refresh(UUID requestId) {
        RequestView v = get(requestId);
        documents.requireView(v.documentId());
        apply(v);
        return get(requestId);
    }

    @Transactional
    public RequestView cancel(UUID requestId, String reason) {
        RequestView v = get(requestId);
        documents.forSigning(v.documentId()); // manage access
        if (!ESignatureProvider.SENT.equals(v.status())) {
            throw ApiException.conflict("esign-finished", "The request is " + v.status());
        }
        provider().cancel(TenantContext.current().tenantId(), refOf(requestId));
        finish(v, "CANCELLED", reason, null, null);
        return get(requestId);
    }

    /** Every open request of every tenant (polling task); each request in its own transaction. */
    public int pollAll() {
        if (provider.getIfAvailable() == null) {
            return 0;
        }
        int changed = 0;
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                changed += TenantContext.callWith(new TenantContext(tenant, null, "esign-poll", null, null), () -> {
                    List<UUID> open = tx.execute(s -> jdbc.sql("""
                            select id from core.esign_request where status = 'SENT'
                             order by coalesce(last_checked_at, requested_at) limit 200""").query(UUID.class).list());
                    int n = 0;
                    for (UUID id : open) {
                        try {
                            if (Boolean.TRUE.equals(tx.execute(s -> apply(get(id))))) {
                                n++;
                            }
                        } catch (RuntimeException e) {
                            log.warn("E-signature request {} could not be refreshed: {}", id, e.toString());
                        }
                    }
                    return n;
                });
            } catch (Exception e) {
                log.error("E-signature polling of tenant {} failed", tenant, e);
            }
        }
        return changed;
    }

    /** Applies the provider's state to an open request; true when it reached an end state. */
    private boolean apply(RequestView v) {
        if (!ESignatureProvider.SENT.equals(v.status())) {
            return false;
        }
        ESignatureProvider p = provider();
        UUID tenant = TenantContext.current().tenantId();
        String ref = refOf(v.id());
        Status st = p.status(tenant, ref);
        List<Map<String, Object>> signers = new ArrayList<>(v.signers());
        for (Map<String, Object> s : signers) {
            st.signers().stream().filter(x -> x.email().equalsIgnoreCase(String.valueOf(s.get("email")))).findFirst()
                    .ifPresent(x -> {
                        s.put("status", x.status());
                        s.put("signedAt", x.signedAt() == null ? null : x.signedAt().toString());
                        s.put("declineReason", x.declineReason());
                    });
        }
        jdbc.sql("""
                update core.esign_request set signers = cast(:s as jsonb), last_checked_at = now(), updated_at = now()
                 where id = :id""").param("s", json.write(signers)).param("id", v.id()).update();
        switch (st.state()) {
            case ESignatureProvider.SIGNED -> {
                SignedDocument signed = p.fetchSigned(tenant, ref);
                int version = documents.storeSigned(v.documentId(), signed.fileName(), "application/pdf", signed.pdf());
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("certificates", signed.certificates());
                evidence.put("auditTrail", signed.auditTrail());
                finish(v, "SIGNED", null, version, evidence);
                return true;
            }
            case ESignatureProvider.DECLINED, ESignatureProvider.EXPIRED, ESignatureProvider.FAILED -> {
                finish(v, st.state(), st.reason(), null, null);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void finish(RequestView v, String status, String reason, Integer signedVersion, Map<String, Object> evidence) {
        jdbc.sql("""
                update core.esign_request set status = :st, failure_reason = :r, signed_version_no = :v,
                       evidence = cast(:e as jsonb), finished_at = now(), updated_at = now()
                 where id = :id and status = 'SENT'""")
                .param("st", status).param("r", reason).param("v", signedVersion)
                .param("e", evidence == null ? null : json.write(evidence)).param("id", v.id()).update();
        Map<String, String> details = new LinkedHashMap<>();
        details.put("requestId", v.id().toString());
        details.put("status", status);
        if (signedVersion != null) {
            details.put("signedVersionNo", String.valueOf(signedVersion));
        }
        audit.append(AuditWriter.Event.ofCurrentActor("ESIGN_" + status, "core", "document", v.documentId(), null,
                details, false));
        if (v.requestedBy() != null) {
            String title = jdbc.sql("select title from core.document where id = :d").param("d", v.documentId())
                    .query(String.class).single();
            notifications.send(new Notifications.SendRequest(RecordsNotificationTemplates.ESIGN_FINISHED, "core",
                    Notifications.Recipients.users(v.requestedBy()), Map.of("title", title, "status", status),
                    "core.esign_request", v.id(), "/core/documents/" + v.documentId(),
                    "esign-finished:" + v.id(), null));
        }
    }

    private static List<Signer> validate(List<SignerInput> signers) {
        if (signers == null || signers.isEmpty() || signers.size() > MAX_SIGNERS) {
            throw ApiException.unprocessable("invalid-signers", "1 to " + MAX_SIGNERS + " signers are required");
        }
        List<Signer> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (SignerInput s : signers) {
            if (s == null || s.name() == null || s.name().isBlank() || s.email() == null
                    || !EMAIL.matcher(s.email().strip()).matches()) {
                throw ApiException.unprocessable("invalid-signers", "Every signer needs a name and a valid e-mail");
            }
            if (!seen.add(s.email().strip().toLowerCase(java.util.Locale.ROOT))) {
                throw ApiException.unprocessable("invalid-signers", "A signer is listed twice");
            }
            out.add(new Signer(out.size() + 1, s.name().strip(), s.email().strip()));
        }
        return out;
    }

    private String refOf(UUID id) {
        return jdbc.sql("select provider_ref from core.esign_request where id = :id").param("id", id)
                .query(String.class).single();
    }

    private static final String SELECT = """
            select id, document_id, source_version_no, provider, status, signers::text, message, signed_version_no,
                   evidence::text, failure_reason, requested_by, requested_at, last_checked_at, finished_at
              from core.esign_request
            """;

    private RequestView get(UUID id) {
        return jdbc.sql(SELECT + " where id = :id").param("id", id).query((rs, n) -> map(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("E-signature request", id));
    }

    private RequestView map(java.sql.ResultSet rs) throws java.sql.SQLException {
        String ev = rs.getString(9);
        return new RequestView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getString(4), rs.getString(5), json.listOfMaps(rs.getString(6)), rs.getString(7),
                (Integer) rs.getObject(8), ev == null ? null : json.map(ev), rs.getString(10),
                rs.getObject(11, UUID.class), rs.getObject(12, OffsetDateTime.class).toInstant(),
                instant(rs.getObject(13, OffsetDateTime.class)), instant(rs.getObject(14, OffsetDateTime.class)));
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
