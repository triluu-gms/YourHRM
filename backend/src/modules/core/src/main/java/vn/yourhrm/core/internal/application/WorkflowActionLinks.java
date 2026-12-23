package vn.yourhrm.core.internal.application;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Signed one-time approval links (BR-CORE-059) for e-mail, and through {@code ApprovalChannelAdapter} for Zalo /
 * mobile. A link is {@code <tenantId>.<linkId>.<secret>.<hmac>}, HMAC-SHA256 signed with
 * {@code yhrm.core.workflow.action-links.signing-key}; only the SHA-256 of the secret is stored
 * ({@code core.workflow_action_link}). A link acts for its recipient only, on one task, once, and expires after
 * {@code yhrm.core.workflow.action-links.validity} (default and maximum 72 hours). Links are never logged.
 *
 * <p>Without a configured key a random key is used, so links stay valid on this instance only until it restarts
 * (development); production sets the key in every instance.
 */
@Component
public class WorkflowActionLinks {

    private static final Logger log = LoggerFactory.getLogger(WorkflowActionLinks.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    static final Duration MAX_VALIDITY = Duration.ofHours(72);

    private final JdbcClient jdbc;
    private final BusinessClock clock;
    private final byte[] signingKey;
    private final boolean enabled;
    private final Duration validity;
    private final SecureRandom random = new SecureRandom();

    public WorkflowActionLinks(JdbcClient jdbc, BusinessClock clock,
            @Value("${yhrm.core.workflow.action-links.signing-key:}") String signingKey,
            @Value("${yhrm.core.workflow.action-links.enabled:true}") boolean enabled,
            @Value("${yhrm.core.workflow.action-links.validity:72h}") Duration validity) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
        if (validity.isNegative() || validity.isZero() || validity.compareTo(MAX_VALIDITY) > 0) {
            throw new IllegalStateException("yhrm.core.workflow.action-links.validity must be within (0, 72h]");
        }
        this.validity = validity;
        if (signingKey == null || signingKey.isBlank()) {
            byte[] k = new byte[32];
            random.nextBytes(k);
            this.signingKey = k;
            if (enabled) {
                log.warn("yhrm.core.workflow.action-links.signing-key is not set: approval links from e-mail are "
                        + "valid on this instance only until it restarts");
            }
        } else {
            this.signingKey = signingKey.getBytes(StandardCharsets.UTF_8);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    /** A verified link: tenant and link id; the row is read in the tenant's transaction. */
    public record Parsed(UUID tenantId, UUID linkId, byte[] secret) {
    }

    /** The stored link row. */
    public record LinkRow(UUID id, UUID taskId, UUID recipient, String channel, byte[] secretSha256, Instant expiresAt,
            Instant usedAt, Instant revokedAt) {
    }

    /** Issues a link of {@code channel} for the recipient of a task; in the tenant's Core transaction. */
    public String issue(UUID tenantId, UUID taskId, UUID recipient, String channel) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        Instant now = clock.now();
        UUID id = vn.yourhrm.shared.common.id.Ids.newId();
        jdbc.sql("""
                        insert into core.workflow_action_link (tenant_id, id, workflow_task_id, recipient_user_id, channel,
                               secret_sha256, expires_at, created_at)
                        values (:t, :id, :task, :u, :c, :h, :exp, :now)""")
                .param("t", tenantId).param("id", id).param("task", taskId).param("u", recipient).param("c", channel)
                .param("h", sha256(secret)).param("exp", Timestamp.from(now.plus(validity)))
                .param("now", Timestamp.from(now)).update();
        String body = tenantId + "." + id + "." + B64.encodeToString(secret);
        return body + "." + sign(body);
    }

    /** The tenant a link claims, after its signature was checked; no database access. */
    public Optional<Parsed> parse(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String[] p = token.strip().split("\\.");
        if (p.length != 4) {
            return Optional.empty();
        }
        String body = p[0] + "." + p[1] + "." + p[2];
        if (!MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.US_ASCII),
                p[3].getBytes(StandardCharsets.US_ASCII))) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Parsed(UUID.fromString(p[0]), UUID.fromString(p[1]), B64D.decode(p[2])));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The live link row of {@code parsed} (in the claimed tenant's transaction): secret matches, not used, not revoked,
     * not expired; else 401 {@code action-link-invalid} (one message for every reason).
     */
    public LinkRow verify(Parsed parsed, boolean lock) {
        LinkRow row = jdbc.sql("""
                        select id, workflow_task_id, recipient_user_id, channel, secret_sha256, expires_at, used_at,
                               revoked_at
                          from core.workflow_action_link where tenant_id = :t and id = :id""" + (lock ? " for update" : ""))
                .param("t", parsed.tenantId()).param("id", parsed.linkId())
                .query((rs, n) -> new LinkRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getBytes(5), rs.getTimestamp(6).toInstant(),
                        instant(rs.getTimestamp(7)), instant(rs.getTimestamp(8))))
                .optional().orElseThrow(WorkflowActionLinks::invalid);
        if (!MessageDigest.isEqual(row.secretSha256(), sha256(parsed.secret())) || row.usedAt() != null
                || row.revokedAt() != null || !clock.now().isBefore(row.expiresAt())) {
            throw invalid();
        }
        return row;
    }

    /** The link was used for {@code action}; every other live link of the task is revoked. */
    public void markUsed(UUID tenantId, LinkRow row, String action) {
        jdbc.sql("update core.workflow_action_link set used_at = now(), used_action = :a where tenant_id = :t and id = :id")
                .param("a", action).param("t", tenantId).param("id", row.id()).update();
        revokeTask(tenantId, row.taskId());
    }

    /** Revokes the live links of a task (it was decided or moved to someone else). */
    public int revokeTask(UUID tenantId, UUID taskId) {
        return jdbc.sql("""
                        update core.workflow_action_link set revoked_at = now()
                         where tenant_id = :t and workflow_task_id = :task and used_at is null and revoked_at is null""")
                .param("t", tenantId).param("task", taskId).update();
    }

    static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "action-link-invalid",
                "The link is invalid, expired or was already used; open the request in YourHRM");
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            return B64.encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    /** Actions a link may carry. */
    static final List<String> ACTIONS = List.of("APPROVE", "REJECT");
}
