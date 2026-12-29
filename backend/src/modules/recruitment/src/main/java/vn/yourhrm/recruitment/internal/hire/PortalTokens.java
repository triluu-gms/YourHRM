package vn.yourhrm.recruitment.internal.hire;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.internal.hire.PortalSigningKeys.SigningKey;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Candidate portal identity (C25, NFR-REC-011) behind a port until the SaaS platform offers candidate magic-link
 * accounts (GAP-052). Two credentials, both HMAC-SHA256 signed with the tenant's portal key from the keyring
 * ({@link PortalSigningKeys}, D-rec-dev4-02: no signing key in configuration) and carrying the key version:
 * <ul>
 *   <li>the <b>link</b> {@code <tenantId>.<linkId>.<secret>.<keyVersion>.<sig>}: single tenant, time-limited
 *       ({@code rec.candidate_portal_token.expires_at}), revocable; only the SHA-256 of the secret is stored;</li>
 *   <li>the <b>session</b> {@code s.<tenantId>.<linkId>.<lastActivityEpochSecond>.<keyVersion>.<sig>} returned by
 *       every portal call: sliding, refused after {@code idle_seconds} (30 min) without activity; the link row must
 *       still be live. A new session is always signed with the ACTIVE key, so sessions move on to a rotated key.</li>
 * </ul>
 * A token verifies with the ACTIVE key version, or with the version retired last while its grace period lasts.
 *
 * <p>Every verification is audited (D-rec-dev4-02 (2)): Core audit business action {@value #AUDIT_ACTION} on
 * {@code candidate_portal_link} = the link id, details {@code operation, outcome, purpose, applicationId, keyVersion},
 * never personal data. Core writes it in its own transaction, so a refused access stays recorded even though the
 * portal call fails. A token whose signature does not verify names no trustworthy tenant: it is refused and not
 * written to any tenant's audit. A link of a closed application (HIRED / REJECTED / WITHDRAWN / CLOSED) is refused;
 * the database also revokes it when the application closes. Tokens are never logged.
 */
@Component
public class PortalTokens {

    /** Audit action of every portal access. */
    public static final String AUDIT_ACTION = "PORTAL_ACCESS";

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    private static final Set<String> CLOSED = Set.of("HIRED", "REJECTED", "WITHDRAWN", "CLOSED");

    /** A verified link or session. */
    public record PortalIdentity(UUID tenantId, UUID linkId, String session) {
    }

    /** The row of a live link (read in the tenant's transaction). */
    public record LinkRow(UUID id, UUID candidateId, UUID applicationId, String purpose, byte[] secretSha256,
            Instant expiresAt, int idleSeconds, Instant revokedAt) {
    }

    private final RecDb db;
    private final BusinessClock clock;
    private final PortalSigningKeys keys;
    private final AuditLog audit;
    private final SecureRandom random = new SecureRandom();

    public PortalTokens(RecDb db, BusinessClock clock, PortalSigningKeys keys, AuditLog audit) {
        this.db = db;
        this.clock = clock;
        this.keys = keys;
        this.audit = audit;
    }

    /** Issues a link of {@code purpose}; inside the tenant's Recruitment transaction. */
    public String issue(UUID tenantId, UUID candidateId, UUID applicationId, String purpose, Duration validity,
            UUID createdBy) {
        SigningKey key = keys.signingKeyForIssue(tenantId);
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        UUID id = db.jdbc().sql("""
                        insert into rec.candidate_portal_token (tenant_id, candidate_id, application_id, purpose,
                               secret_sha256, expires_at, created_by)
                        values (:t, :c, :a, :p, :h, :exp, :u) returning id""")
                .param("t", tenantId).param("c", candidateId).param("a", applicationId).param("p", purpose)
                .param("h", sha256(secret)).param("exp", java.sql.Timestamp.from(clock.now().plus(validity)))
                .param("u", createdBy).query(UUID.class).single();
        String body = tenantId + "." + id + "." + B64.encodeToString(secret) + "." + key.version();
        return body + "." + sign(key, body);
    }

    /** Revokes every live link of the candidate (e.g. hired, anonymised). */
    public int revokeAll(UUID tenantId, UUID candidateId) {
        return db.jdbc().sql("update rec.candidate_portal_token set revoked_at = now() "
                        + "where tenant_id = :t and candidate_id = :c and revoked_at is null")
                .param("t", tenantId).param("c", candidateId).update();
    }

    /**
     * The tenant a link or session claims, after its signature was checked with that tenant's key (read from the
     * keyring store in a short transaction bound to the claimed tenant when none is bound yet). Empty when the token is
     * malformed, its key version no longer verifies or the signature is wrong.
     */
    public Optional<UUID> tenantOf(String token) {
        return parse(token).filter(p -> signatureValid(p)).map(p -> p.tenantId);
    }

    /**
     * Verifies a link (first visit) or session inside the claimed tenant's Recruitment transaction and returns the
     * link row plus a fresh session. 401 {@code portal-link-invalid} / {@code portal-session-expired}. Audited as
     * operation {@code ACCESS}.
     */
    public Verified verify(String token) {
        return verify(token, "ACCESS");
    }

    /**
     * {@link #verify(String)} naming the portal operation in the audit record (e.g. {@code OPEN},
     * {@code SUBMIT_ITEM}, {@code UPLOAD_SCAN}): upper-case code, no personal data.
     */
    public Verified verify(String token, String operation) {
        Parsed p = parse(token).filter(this::signatureValid).orElseThrow(PortalTokens::invalid);
        LinkRow row = db.jdbc().sql("""
                        select id, candidate_id, application_id, purpose, secret_sha256, expires_at, idle_seconds,
                               revoked_at
                          from rec.candidate_portal_token where tenant_id = :t and id = :id""")
                .param("t", p.tenantId).param("id", p.linkId)
                .query((rs, n) -> new LinkRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getBytes(5),
                        rs.getTimestamp(6).toInstant(), rs.getInt(7),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()))
                .optional().orElse(null);
        if (row == null) {
            throw denied(p, null, operation, "DENIED_UNKNOWN_LINK", invalid());
        }
        Instant now = clock.now();
        if (row.revokedAt() != null) {
            throw denied(p, row, operation, "DENIED_REVOKED", invalid());
        }
        if (!now.isBefore(row.expiresAt())) {
            throw denied(p, row, operation, "DENIED_EXPIRED", invalid());
        }
        if (row.applicationId() != null && !"PRIVACY".equals(row.purpose())) {
            String status = db.jdbc().sql("select status from rec.application where tenant_id = :t and id = :a")
                    .param("t", p.tenantId).param("a", row.applicationId()).query(String.class).optional()
                    .orElse(null);
            if (status == null || CLOSED.contains(status)) {
                throw denied(p, row, operation, "DENIED_APPLICATION_CLOSED", invalid());
            }
        }
        if (p.session) {
            if (now.getEpochSecond() - p.lastActivity > row.idleSeconds()) {
                throw denied(p, row, operation, "DENIED_IDLE", new ApiException(HttpStatus.UNAUTHORIZED,
                        "portal-session-expired", "The portal session expired after inactivity; open the link again"));
            }
        } else if (!MessageDigest.isEqual(row.secretSha256(), sha256(p.secret))) {
            throw denied(p, row, operation, "DENIED_SECRET", invalid());
        }
        db.jdbc().sql("update rec.candidate_portal_token set last_used_at = now(), use_count = use_count + 1 "
                        + "where tenant_id = :t and id = :id")
                .param("t", p.tenantId).param("id", row.id()).update();
        record(p, row, operation, "GRANTED");
        SigningKey current = keys.currentKey(p.tenantId);
        String body = "s." + p.tenantId + "." + row.id() + "." + now.getEpochSecond() + "." + current.version();
        return new Verified(row, body + "." + sign(current, body));
    }

    /** A verified link and the session to use for the next call. */
    public record Verified(LinkRow link, String session) {
    }

    private record Parsed(boolean session, UUID tenantId, UUID linkId, byte[] secret, long lastActivity,
            int keyVersion, String body, String signature) {
    }

    private Optional<Parsed> parse(String token) {
        if (token == null || token.length() > 400) {
            return Optional.empty();
        }
        try {
            int cut = token.lastIndexOf('.');
            if (cut < 0) {
                return Optional.empty();
            }
            String body = token.substring(0, cut);
            String sig = token.substring(cut + 1);
            String[] f = body.split("\\.");
            if (f.length == 5 && "s".equals(f[0])) {
                return Optional.of(new Parsed(true, UUID.fromString(f[1]), UUID.fromString(f[2]), null,
                        Long.parseLong(f[3]), Integer.parseInt(f[4]), body, sig));
            }
            if (f.length == 4 && !"s".equals(f[0])) {
                return Optional.of(new Parsed(false, UUID.fromString(f[0]), UUID.fromString(f[1]), B64D.decode(f[2]),
                        0, Integer.parseInt(f[3]), body, sig));
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private boolean signatureValid(Parsed p) {
        return keys.verifyingKey(p.tenantId, p.keyVersion)
                .map(k -> MessageDigest.isEqual(sign(k, p.body).getBytes(StandardCharsets.US_ASCII),
                        p.signature.getBytes(StandardCharsets.US_ASCII)))
                .orElse(false);
    }

    private ApiException denied(Parsed p, LinkRow row, String operation, String outcome, ApiException error) {
        record(p, row, operation, outcome);
        return error;
    }

    private void record(Parsed p, LinkRow row, String operation, String outcome) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("channel", "candidate-portal");
        details.put("operation", operation == null ? "ACCESS" : operation);
        details.put("outcome", outcome);
        details.put("credential", p.session ? "SESSION" : "LINK");
        details.put("keyVersion", Integer.toString(p.keyVersion));
        if (row != null) {
            details.put("purpose", row.purpose());
            if (row.applicationId() != null) {
                details.put("applicationId", row.applicationId().toString());
            }
        }
        audit.record(new BusinessAction(AUDIT_ACTION, "rec", "candidate_portal_link", p.linkId, null, details));
    }

    private static String sign(SigningKey key, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.key(), "HmacSHA256"));
            return B64.encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Signing failed", e);
        }
    }

    private static byte[] sha256(byte[] v) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(v);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "portal-link-invalid",
                "The link is invalid, expired or was revoked");
    }
}
