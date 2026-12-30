package vn.yourhrm.recruitment.internal.candidate;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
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
 * Field-level encryption of a candidate's P3 columns (e-mail, phone, address, identity document, parsed CV; D8,
 * ADR-0026, DESIGN §7.6/§9.3): AES-256-GCM under the CANDIDATE's own subject key ({@code saas.subject_key},
 * subject_type {@value #SUBJECT_TYPE}, subject_id = candidate id), a random 96-bit IV in front of the ciphertext and
 * {@code candidateId|column} as associated data. Destroying the candidate's key crypto-shreds every value (retention,
 * NFR-REC-009). Blind indexes are HMAC-SHA256 under the TENANT blind-index key over the normalised value (they survive
 * the key destruction, so the anonymiser nulls them). Plain values never reach logs, events or exceptions.
 *
 * <p>The one cipher of the module: AAD columns are the bare column names {@code email}, {@code phone},
 * {@code address}, {@code id_doc} and {@code parsed} (candidate files); other slices' own tables use their own column
 * names (pre-boarding items).
 */
@Component
public class CandidateCipher {

    /** {@code saas.subject_key.subject_type} of a candidate. */
    public static final String SUBJECT_TYPE = "CANDIDATE";

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int BIDX_BYTES = 16;

    /** An encrypted value and the subject-key version it was encrypted with. */
    public record Sealed(byte[] ciphertext, int keyVersion) {
    }

    private final ObjectProvider<SubjectKeys> subjectKeys;
    private final SecureRandom random = new SecureRandom();

    public CandidateCipher(ObjectProvider<SubjectKeys> subjectKeys) {
        this.subjectKeys = subjectKeys;
    }

    /** Encrypts {@code plaintext} of the candidate for {@code column}; null / blank stays null. */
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

    /** Destroys the candidate's subject key: every value it encrypted is unreadable from now on (NFR-REC-009). */
    public void shred(UUID tenantId, UUID candidateId) {
        keys().destroy(tenantId, SUBJECT_TYPE, candidateId);
    }

    /** Blind index of an already {@linkplain #normaliseEmail normalised} value; null stays null. */
    public byte[] blindIndex(UUID tenantId, String kind, String normalised) {
        if (normalised == null || normalised.isBlank()) {
            return null;
        }
        byte[] key = keys().blindIndexKey(tenantId);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Arrays.copyOf(mac.doFinal((kind + ":" + normalised).getBytes(StandardCharsets.UTF_8)), BIDX_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Computing a blind index failed", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public byte[] emailIndex(UUID tenantId, String email) {
        return blindIndex(tenantId, "email", normaliseEmail(email));
    }

    public byte[] phoneIndex(UUID tenantId, String phone) {
        return blindIndex(tenantId, "phone", normalisePhone(phone));
    }

    public byte[] idDocIndex(UUID tenantId, String idDoc) {
        return blindIndex(tenantId, "id_doc", normaliseId(idDoc));
    }

    /** E-mail normal form: NFKC, trimmed, lower case. */
    public static String normaliseEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return Normalizer.normalize(email.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /**
     * Phone normal form (BR-REC-023): digits only with the VN country code, "0912 345 678", "+84 912345678" and
     * "84912345678" all become "+84912345678". Other international numbers keep their "+" prefix.
     */
    public static String normalisePhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String s = phone.strip();
        boolean plus = s.startsWith("+") || s.startsWith("00");
        String digits = s.replaceAll("\\D", "");
        if (s.startsWith("00")) {
            digits = digits.substring(2);
        }
        if (digits.isEmpty()) {
            return null;
        }
        if (!plus && digits.startsWith("0")) {
            return "+84" + digits.substring(1);
        }
        if (!plus && digits.startsWith("84") && digits.length() >= 11) {
            return "+" + digits;
        }
        return "+" + digits;
    }

    /** Identity document normal form: NFKC, upper case, without spaces, dots and dashes. */
    public static String normaliseId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT).replaceAll("[\\s.\\-]", "");
    }

    /** The last (up to) four characters; null stays null. */
    public static String last4(String normalised) {
        if (normalised == null) {
            return null;
        }
        return normalised.length() <= 4 ? normalised : normalised.substring(normalised.length() - 4);
    }

    private SubjectKeys keys() {
        SubjectKeys k = subjectKeys.getIfAvailable();
        if (k == null) {
            throw ApiException.unprocessable("keyring-unavailable",
                    "The personal-data keyring is not available; candidate contact data cannot be stored");
        }
        return k;
    }

    private static byte[] aad(UUID candidateId, String column) {
        return (candidateId + "|" + column).getBytes(StandardCharsets.UTF_8);
    }
}
