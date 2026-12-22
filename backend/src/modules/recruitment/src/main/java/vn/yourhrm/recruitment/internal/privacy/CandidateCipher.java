package vn.yourhrm.recruitment.internal.privacy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.crypto.SubjectKeys;
import vn.yourhrm.shared.common.crypto.SubjectKeys.SubjectKey;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Field-level encryption of a candidate's P3 values (ADR-0026, DESIGN §7.6/§9.3, D8): AES-256-GCM under the
 * CANDIDATE subject key ({@code saas.subject_key} subject_type CANDIDATE, subject_id = candidate id), a random 96-bit
 * IV in front of the ciphertext and {@code candidateId|column} as associated data. Destroying the candidate's key
 * (retention, erasure) crypto-shreds every value. Blind indexes are HMAC-SHA256 under the tenant key and must be nulled
 * on anonymisation ({@code candidate_anonymised_ck}). Plain values never reach logs, events or exceptions.
 *
 * <p>REC-INTEGRATE: the same scheme as Dev2's candidate contact columns (one cipher for the module).
 */
@Component("privacyCandidateCipher")
public class CandidateCipher {

    public static final String SUBJECT_TYPE = "CANDIDATE";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** An encrypted value and the subject-key version it was encrypted with. */
    public record Sealed(byte[] ciphertext, int keyVersion) {
    }

    private final ObjectProvider<SubjectKeys> subjectKeys;
    private final SecureRandom random = new SecureRandom();

    public CandidateCipher(ObjectProvider<SubjectKeys> subjectKeys) {
        this.subjectKeys = subjectKeys;
    }

    /** Encrypts a value of the candidate for {@code column}; null / blank stays null. */
    public Sealed encrypt(UUID tenantId, UUID candidateId, String column, String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        SubjectKey key = keys().current(tenantId, SUBJECT_TYPE, candidateId);
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.plaintext(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(aad(candidateId, column));
            byte[] ct = c.doFinal(plaintext.strip().getBytes(StandardCharsets.UTF_8));
            return new Sealed(ByteBuffer.allocate(IV_BYTES + ct.length).put(iv).put(ct).array(), key.version());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encrypting " + column + " failed", e);
        } finally {
            Arrays.fill(key.plaintext(), (byte) 0);
        }
    }

    /**
     * Decrypts a value of {@link #encrypt}; null stays null.
     *
     * @throws ApiException 410 {@code candidate-shredded} when the candidate's key was destroyed
     */
    public String decrypt(UUID tenantId, UUID candidateId, String column, byte[] sealed, int keyVersion) {
        if (sealed == null) {
            return null;
        }
        byte[] key;
        try {
            key = keys().key(tenantId, SUBJECT_TYPE, candidateId, keyVersion);
        } catch (IllegalStateException destroyed) {
            throw new ApiException(org.springframework.http.HttpStatus.GONE, "candidate-shredded",
                    "The candidate's personal data was erased");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES));
            c.updateAAD(aad(candidateId, column));
            return new String(c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Decrypting " + column + " failed", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    /** HMAC-SHA256 blind index under the tenant key of a normalised value (upper case, no blanks). */
    public byte[] blindIndex(UUID tenantId, String kind, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        byte[] key = keys().blindIndexKey(tenantId);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal((kind + "|" + value.replaceAll("\\s", "").toUpperCase())
                    .getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Blind index failed", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    /** Destroys the candidate's subject key: every value it encrypted is unreadable from now on (NFR-REC-009). */
    public void shred(UUID tenantId, UUID candidateId) {
        keys().destroy(tenantId, SUBJECT_TYPE, candidateId);
    }

    /** The last 4 characters (display hint), null when absent. */
    public static String last4(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String s = value.replaceAll("\\s", "");
        return s.length() <= 4 ? s : s.substring(s.length() - 4);
    }

    private SubjectKeys keys() {
        SubjectKeys k = subjectKeys.getIfAvailable();
        if (k == null) {
            throw ApiException.unprocessable("keyring-unavailable",
                    "The personal-data keyring is not available; candidate data cannot be stored");
        }
        return k;
    }

    private static byte[] aad(UUID candidateId, String column) {
        return (candidateId + "|" + column).getBytes(StandardCharsets.UTF_8);
    }
}
