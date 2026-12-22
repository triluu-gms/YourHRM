package vn.yourhrm.recruitment.internal.opening;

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

/**
 * P3 encryption of candidate contacts (rec.candidate *_enc, *_bidx; DDL D8): AES-256-GCM under the candidate's own
 * subject key ({@code saas.subject_key} CANDIDATE), so the retention purge crypto-shreds them; blind indexes are an
 * HMAC under the tenant key. Same layout as People's cipher (12-byte IV in front, AAD {@code subjectId|column}).
 * {@code // REC-INTEGRATE}: used by the career-site intake writer only; Dev2's candidate module owns the canonical one.
 */
@Component("openingCandidateCipher")
class CandidateCipher {

    static final String CANDIDATE = "CANDIDATE";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int BIDX_BYTES = 16;

    record Sealed(byte[] ciphertext, int keyVersion) {
    }

    private final ObjectProvider<SubjectKeys> subjectKeys;
    private final SecureRandom random = new SecureRandom();

    CandidateCipher(ObjectProvider<SubjectKeys> subjectKeys) {
        this.subjectKeys = subjectKeys;
    }

    Sealed encrypt(UUID tenantId, UUID candidateId, String column, String plaintext) {
        if (plaintext == null) {
            return null;
        }
        SubjectKey key = keys().current(tenantId, CANDIDATE, candidateId);
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.plaintext(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD((candidateId + "|" + column).getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new Sealed(ByteBuffer.allocate(IV_BYTES + ct.length).put(iv).put(ct).array(), key.version());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encrypting " + column + " failed", e);
        } finally {
            Arrays.fill(key.plaintext(), (byte) 0);
        }
    }

    byte[] blindIndex(UUID tenantId, String normalised) {
        if (normalised == null) {
            return null;
        }
        byte[] key = keys().blindIndexKey(tenantId);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Arrays.copyOf(mac.doFinal(normalised.getBytes(StandardCharsets.UTF_8)), BIDX_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Computing a blind index failed", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    /** E-mail for the duplicate check (BR-REC-023): NFKC, trimmed, lower case. */
    static String email(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return Normalizer.normalize(email.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** Phone in +84 form: digits only, a leading 0 becomes +84 (DDL comment of phone_bidx). */
    static String phone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        if (phone.strip().startsWith("+")) {
            return "+" + digits;
        }
        return digits.startsWith("0") ? "+84" + digits.substring(1) : "+" + digits;
    }

    private SubjectKeys keys() {
        SubjectKeys k = subjectKeys.getIfAvailable();
        if (k == null) {
            throw new IllegalStateException("No key service (SubjectKeys) is available: candidate data cannot be stored");
        }
        return k;
    }
}
