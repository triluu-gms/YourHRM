package vn.yourhrm.recruitment.internal.hire;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Candidate portal identity (C25, NFR-REC-011) behind a port until the SaaS platform offers candidate magic-link
 * accounts (GAP-052). Two credentials, both HMAC-SHA256 signed with {@code yhrm.recruitment.portal.signing-key}:
 * <ul>
 *   <li>the <b>link</b> {@code <tenantId>.<linkId>.<secret>.<sig>}: single tenant, time-limited
 *       ({@code rec.candidate_portal_token.expires_at}), revocable; only the SHA-256 of the secret is stored;</li>
 *   <li>the <b>session</b> {@code s.<tenantId>.<linkId>.<lastActivityEpochSecond>.<sig>} returned by every portal call:
 *       sliding, refused after {@code idle_seconds} (30 min) without activity; the link row must still be live.</li>
 * </ul>
 * Tokens are never logged.
 */
@Component
public class PortalTokens {

    private static final Logger log = LoggerFactory.getLogger(PortalTokens.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    /** A verified link or session. */
    public record PortalIdentity(UUID tenantId, UUID linkId, String session) {
    }

    /** The row of a live link (read in the tenant's transaction). */
    public record LinkRow(UUID id, UUID candidateId, UUID applicationId, String purpose, byte[] secretSha256,
            Instant expiresAt, int idleSeconds, Instant revokedAt) {
    }

    private final RecDb db;
    private final BusinessClock clock;
    private final byte[] signingKey;
    private final SecureRandom random = new SecureRandom();

    public PortalTokens(RecDb db, BusinessClock clock,
            @Value("${yhrm.recruitment.portal.signing-key:}") String signingKey) {
        this.db = db;
        this.clock = clock;
        if (signingKey == null || signingKey.isBlank()) {
            byte[] k = new byte[32];
            random.nextBytes(k);
            this.signingKey = k;
            log.warn("yhrm.recruitment.portal.signing-key is not set: candidate portal links are valid on this "
                    + "instance only until it restarts");
        } else {
            this.signingKey = signingKey.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Issues a link of {@code purpose}; inside the tenant's Recruitment transaction. */
    public String issue(UUID tenantId, UUID candidateId, UUID applicationId, String purpose, Duration validity,
            UUID createdBy) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        UUID id = db.jdbc().sql("""
                        insert into rec.candidate_portal_token (tenant_id, candidate_id, application_id, purpose,
                               secret_sha256, expires_at, created_by)
                        values (:t, :c, :a, :p, :h, :exp, :u) returning id""")
                .param("t", tenantId).param("c", candidateId).param("a", applicationId).param("p", purpose)
                .param("h", sha256(secret)).param("exp", java.sql.Timestamp.from(clock.now().plus(validity)))
                .param("u", createdBy).query(UUID.class).single();
        String body = tenantId + "." + id + "." + B64.encodeToString(secret);
        return body + "." + sign(body);
    }

    /** Revokes every live link of the candidate (e.g. hired, anonymised). */
    public int revokeAll(UUID tenantId, UUID candidateId) {
        return db.jdbc().sql("update rec.candidate_portal_token set revoked_at = now() "
                        + "where tenant_id = :t and candidate_id = :c and revoked_at is null")
                .param("t", tenantId).param("c", candidateId).update();
    }

    /** The tenant a link or session claims, after its signature was checked; no database access. */
    public Optional<UUID> tenantOf(String token) {
        return parse(token).map(p -> p.tenantId);
    }

    /**
     * Verifies a link (first visit) or session inside the claimed tenant's Recruitment transaction and returns the
     * link row plus a fresh session. 401 {@code portal-link-invalid} / {@code portal-session-expired}.
     */
    public Verified verify(String token) {
        Parsed p = parse(token).orElseThrow(PortalTokens::invalid);
        LinkRow row = db.jdbc().sql("""
                        select id, candidate_id, application_id, purpose, secret_sha256, expires_at, idle_seconds,
                               revoked_at
                          from rec.candidate_portal_token where tenant_id = :t and id = :id""")
                .param("t", p.tenantId).param("id", p.linkId)
                .query((rs, n) -> new LinkRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getBytes(5),
                        rs.getTimestamp(6).toInstant(), rs.getInt(7),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant()))
                .optional().orElseThrow(PortalTokens::invalid);
        Instant now = clock.now();
        if (row.revokedAt() != null || !now.isBefore(row.expiresAt())) {
            throw invalid();
        }
        if (p.session) {
            if (now.getEpochSecond() - p.lastActivity > row.idleSeconds()) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "portal-session-expired",
                        "The portal session expired after inactivity; open the link again");
            }
        } else if (!MessageDigest.isEqual(row.secretSha256(), sha256(p.secret))) {
            throw invalid();
        }
        db.jdbc().sql("update rec.candidate_portal_token set last_used_at = now(), use_count = use_count + 1 "
                        + "where tenant_id = :t and id = :id")
                .param("t", p.tenantId).param("id", row.id()).update();
        String body = "s." + p.tenantId + "." + row.id() + "." + now.getEpochSecond();
        return new Verified(row, body + "." + sign(body));
    }

    /** A verified link and the session to use for the next call. */
    public record Verified(LinkRow link, String session) {
    }

    private record Parsed(boolean session, UUID tenantId, UUID linkId, byte[] secret, long lastActivity) {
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
            if (!MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.US_ASCII),
                    token.substring(cut + 1).getBytes(StandardCharsets.US_ASCII))) {
                return Optional.empty();
            }
            String[] f = body.split("\\.");
            if (f.length == 4 && "s".equals(f[0])) {
                return Optional.of(new Parsed(true, UUID.fromString(f[1]), UUID.fromString(f[2]), null,
                        Long.parseLong(f[3])));
            }
            if (f.length == 3) {
                return Optional.of(new Parsed(false, UUID.fromString(f[0]), UUID.fromString(f[1]), B64D.decode(f[2]),
                        0));
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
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
