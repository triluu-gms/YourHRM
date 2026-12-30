package vn.yourhrm.people.internal.application.preboarding;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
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
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Credentials of the pre-hire portal (BR-PPL-061), the same scheme as Recruitment's candidate portal (C25): HMAC-SHA256
 * with {@code yhrm.people.preboarding.signing-key}.
 * <ul>
 *   <li>the <b>link</b> {@code <tenantId>.<invitationId>.<secret>.<sig>}: one tenant, time-limited, revocable (re-issuing
 *       replaces the secret); only the SHA-256 of the secret is stored in {@code hr.preboarding_invitation};</li>
 *   <li>the <b>session</b> {@code p.<tenantId>.<invitationId>.<lastActivityEpochSecond>.<sig>} returned by every portal
 *       call: sliding, refused after the invitation's {@code idle_seconds} without activity.</li>
 * </ul>
 * Pure crypto: the database checks are in {@link PreboardingPortalService}. Tokens are never logged.
 */
@Component
public class PreboardingTokens {

    private static final Logger log = LoggerFactory.getLogger(PreboardingTokens.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    /** A token whose signature is valid. {@code secret} is null for a session. */
    public record Parsed(boolean session, UUID tenantId, UUID invitationId, byte[] secret, long lastActivity) {
    }

    /** A fresh link: the token to hand over and the hash to store. */
    public record Issued(String token, byte[] secretSha256) {
    }

    private final byte[] signingKey;
    private final SecureRandom random = new SecureRandom();

    public PreboardingTokens(@Value("${yhrm.people.preboarding.signing-key:}") String signingKey) {
        if (signingKey == null || signingKey.isBlank()) {
            byte[] k = new byte[32];
            random.nextBytes(k);
            this.signingKey = k;
            log.warn("yhrm.people.preboarding.signing-key is not set: pre-hire portal links are valid on this "
                    + "instance only until it restarts");
        } else {
            this.signingKey = signingKey.getBytes(StandardCharsets.UTF_8);
        }
    }

    public Issued issue(UUID tenantId, UUID invitationId) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String body = tenantId + "." + invitationId + "." + B64.encodeToString(secret);
        return new Issued(body + "." + sign(body), sha256(secret));
    }

    public String session(UUID tenantId, UUID invitationId, Instant now) {
        String body = "p." + tenantId + "." + invitationId + "." + now.getEpochSecond();
        return body + "." + sign(body);
    }

    public Optional<Parsed> parse(String token) {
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
            if (f.length == 4 && "p".equals(f[0])) {
                return Optional.of(new Parsed(true, UUID.fromString(f[1]), UUID.fromString(f[2]), null,
                        Long.parseLong(f[3])));
            }
            if (f.length == 3) {
                return Optional.of(new Parsed(false, UUID.fromString(f[0]), UUID.fromString(f[1]),
                        B64D.decode(f[2]), 0));
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static boolean secretMatches(byte[] storedSha256, byte[] secret) {
        return storedSha256 != null && secret != null && MessageDigest.isEqual(storedSha256, sha256(secret));
    }

    static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "portal-link-invalid",
                "The link is invalid, expired or was revoked");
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
}
