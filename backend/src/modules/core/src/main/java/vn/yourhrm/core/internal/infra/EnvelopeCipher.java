package vn.yourhrm.core.internal.infra;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.crypto.DataKeys;
import vn.yourhrm.shared.common.crypto.DataKeys.DataKey;
import vn.yourhrm.shared.common.crypto.SubjectKeys;
import vn.yourhrm.shared.common.crypto.SubjectKeys.SubjectKey;

/**
 * Envelope encryption of single P3 values that belong to the company, not to a person (ADR-0026; e.g.
 * {@code core.legal_entity_bank_account.account_no_enc}): a fresh data key from the key service per value, wrapped by
 * the tenant KEK, AES-256-GCM with a random 96-bit IV and {@code context} as associated data (so a value cannot be
 * moved to another row or column). The column holds one self-describing envelope:
 * {@code [format=1][key version: int][wrapped length: short][wrapped key][IV][ciphertext+tag]}.
 *
 * <p>CORE-P2-12: a value that belongs to ONE person is sealed with that data subject's key from the SaaS keyring
 * ({@link SubjectKeys}) instead ({@link #sealForSubject}): {@code [format=2][subject key version: int][IV]
 * [ciphertext+tag]}, same AES-256-GCM and associated data. Destroying the subject's key (DSR erasure) makes exactly
 * that subject's values unreadable ({@link SubjectShreddedException}). {@link #open(UUID, Subject, String, byte[])}
 * reads both formats, so values sealed under the tenant key before stay readable.
 * Plain values never reach logs, events or exceptions.
 */
@Component
public class EnvelopeCipher {

    private static final byte FORMAT = 1;
    private static final byte FORMAT_SUBJECT = 2;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** The data subject a value belongs to (its keyring entry). */
    public record Subject(String type, UUID id) {
    }

    /** The subject's key was destroyed: the value is crypto-shredded. */
    public static final class SubjectShreddedException extends RuntimeException {
        SubjectShreddedException(String context, Throwable cause) {
            super(context + ": the data subject's key was destroyed", cause);
        }
    }

    private final ObjectProvider<DataKeys> dataKeys;
    private final ObjectProvider<SubjectKeys> subjectKeys;
    private final SecureRandom random = new SecureRandom();

    public EnvelopeCipher(ObjectProvider<DataKeys> dataKeys, ObjectProvider<SubjectKeys> subjectKeys) {
        this.dataKeys = dataKeys;
        this.subjectKeys = subjectKeys;
    }

    /** True when {@code envelope} was sealed with a subject key ({@link #sealForSubject}). */
    public static boolean isSubjectSealed(byte[] envelope) {
        return envelope != null && envelope.length > 0 && envelope[0] == FORMAT_SUBJECT;
    }

    /** CORE-P2-12: seals {@code plaintext} with the subject's current key (format 2). */
    public byte[] sealForSubject(UUID tenantId, Subject subject, String context, String plaintext) {
        SubjectKey key = subjects().current(tenantId, subject.type(), subject.id());
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.plaintext(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + 4 + IV_BYTES + ct.length).put(FORMAT_SUBJECT).putInt(key.version()).put(iv)
                    .put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encrypting " + context + " failed", e);
        } finally {
            Arrays.fill(key.plaintext(), (byte) 0);
        }
    }

    /**
     * Opens a value of either format: format 1 with the tenant key, format 2 with {@code subject}'s key.
     *
     * @throws SubjectShreddedException when the subject's key was destroyed
     */
    public String open(UUID tenantId, Subject subject, String context, byte[] envelope) {
        if (!isSubjectSealed(envelope)) {
            return open(tenantId, context, envelope);
        }
        if (subject == null) {
            throw new IllegalStateException(context + " is sealed with a subject key but no subject was given");
        }
        ByteBuffer in = ByteBuffer.wrap(envelope);
        in.get();
        int version = in.getInt();
        byte[] key;
        try {
            key = subjects().key(tenantId, subject.type(), subject.id(), version);
        } catch (IllegalStateException e) {
            throw new SubjectShreddedException(context, e);
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, envelope, in.position(), IV_BYTES));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            int start = in.position() + IV_BYTES;
            return new String(c.doFinal(envelope, start, envelope.length - start), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(context + " cannot be decrypted (wrong key or tampered)", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private SubjectKeys subjects() {
        SubjectKeys keys = subjectKeys.getIfAvailable();
        if (keys == null) {
            throw ApiException.conflict("key-service-unavailable", "The key service (subject keys) is not available");
        }
        return keys;
    }

    public byte[] seal(UUID tenantId, String context, String plaintext) {
        DataKey dek = keys().generate(tenantId);
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dek.plaintext(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + 4 + 2 + dek.wrapped().length + IV_BYTES + ct.length).put(FORMAT)
                    .putInt(dek.keyVersion()).putShort((short) dek.wrapped().length).put(dek.wrapped()).put(iv).put(ct)
                    .array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encrypting " + context + " failed", e);
        } finally {
            Arrays.fill(dek.plaintext(), (byte) 0);
        }
    }

    public String open(UUID tenantId, String context, byte[] envelope) {
        ByteBuffer in = ByteBuffer.wrap(envelope);
        if (in.get() != FORMAT) {
            throw new IllegalStateException("Unknown envelope format of " + context);
        }
        int keyVersion = in.getInt();
        byte[] wrapped = new byte[in.getShort()];
        in.get(wrapped);
        byte[] key = keys().unwrap(tenantId, wrapped, keyVersion);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, envelope, in.position(), IV_BYTES));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            int start = in.position() + IV_BYTES;
            return new String(c.doFinal(envelope, start, envelope.length - start), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(context + " cannot be decrypted (wrong key or tampered)", e);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private DataKeys keys() {
        DataKeys keys = dataKeys.getIfAvailable();
        if (keys == null) {
            throw ApiException.conflict("key-service-unavailable", "The key service is not available");
        }
        return keys;
    }
}
