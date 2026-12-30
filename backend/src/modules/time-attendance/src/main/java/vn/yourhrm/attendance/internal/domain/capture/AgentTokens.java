package vn.yourhrm.attendance.internal.domain.capture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P2C Dev3 (BR-ATT-021, NFR-ATT-010): the token of an on-premise connector agent,
 * {@code yda1.<tenant hex>.<credential hex>.<secret>}. The tenant and the credential id are readable (they only say
 * where to look); the 256-bit secret is what authenticates, and only its SHA-256 is stored. Pure functions.
 */
public final class AgentTokens {

    public static final String PREFIX = "yda1";
    private static final Pattern FORMAT = Pattern.compile(
            "^yda1\\.([0-9a-f]{32})\\.([0-9a-f]{32})\\.([A-Za-z0-9_-]{43})$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private AgentTokens() {
    }

    /** A token's parts; {@code secret} never leaves the authentication. */
    public record Parsed(UUID tenantId, UUID credentialId, String secret) {
    }

    /** A new token for the credential {@code id} of {@code tenant}. */
    public static String issue(UUID tenant, UUID id) {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return PREFIX + "." + hex(tenant) + "." + hex(id) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    public static Optional<Parsed> parse(String token) {
        if (token == null) {
            return Optional.empty();
        }
        Matcher m = FORMAT.matcher(token.strip());
        if (!m.matches()) {
            return Optional.empty();
        }
        return Optional.of(new Parsed(uuid(m.group(1)), uuid(m.group(2)), m.group(3)));
    }

    public static byte[] hash(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The secret of a parsed token matches the stored hash (constant time). */
    public static boolean matches(Parsed token, byte[] storedHash) {
        return storedHash != null && MessageDigest.isEqual(hash(token.secret()), storedHash);
    }

    /** Last 4 characters, shown to recognise a credential. */
    public static String hint(String token) {
        return token.substring(token.length() - 4);
    }

    public static String secretOf(String token) {
        return token.substring(token.lastIndexOf('.') + 1);
    }

    private static String hex(UUID id) {
        return id.toString().replace("-", "");
    }

    private static UUID uuid(String hex) {
        return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
                + hex.substring(16, 20) + "-" + hex.substring(20));
    }
}
