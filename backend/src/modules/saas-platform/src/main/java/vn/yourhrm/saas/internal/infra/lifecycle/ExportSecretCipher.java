package vn.yourhrm.saas.internal.infra.lifecycle;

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
import vn.yourhrm.shared.common.crypto.DataKeys;
import vn.yourhrm.shared.common.crypto.DataKeys.DataKey;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Envelope encryption of the offboarding archive passphrase (D-dev2-03, ADR-0026, OD-10 software root): a fresh data
 * key of the tenant from the key service ({@link DataKeys}, wrapped by the tenant KEK), AES-256-GCM with a random
 * 96-bit IV and the associated data {@code EXPORT:saas.tenant_export.passphrase:<exportId>}, so a sealed value cannot
 * be moved to another export or another tenant. Stored in {@code saas.tenant_export.passphrase_enc} as
 * {@code [format=1][key version: int][wrapped length: short][wrapped key][IV][ciphertext+tag]} (the same layout as
 * Core's envelope cipher; SaaS cannot depend on Core). The plaintext exists only in memory, never in SQL, logs or
 * events; destroying the tenant KEK crypto-shreds whatever was left.
 */
@Component
public class ExportSecretCipher {

    static final String PURPOSE = "EXPORT";
    private static final byte FORMAT = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final ObjectProvider<DataKeys> dataKeys;
    private final SecureRandom random = new SecureRandom();

    public ExportSecretCipher(ObjectProvider<DataKeys> dataKeys) {
        this.dataKeys = dataKeys;
    }

    static String context(UUID exportId) {
        return PURPOSE + ":saas.tenant_export.passphrase:" + exportId;
    }

    public byte[] seal(UUID tenantId, UUID exportId, String plaintext) {
        DataKey dek = keys().generate(tenantId);
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dek.plaintext(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(context(exportId).getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + 4 + 2 + dek.wrapped().length + IV_BYTES + ct.length).put(FORMAT)
                    .putInt(dek.keyVersion()).putShort((short) dek.wrapped().length).put(dek.wrapped()).put(iv).put(ct)
                    .array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encrypting the export passphrase failed", e);
        } finally {
            Arrays.fill(dek.plaintext(), (byte) 0);
        }
    }

    public String open(UUID tenantId, UUID exportId, byte[] envelope) {
        ByteBuffer in = ByteBuffer.wrap(envelope);
        if (in.get() != FORMAT) {
            throw new IllegalStateException("Unknown envelope format of the export passphrase");
        }
        int keyVersion = in.getInt();
        byte[] wrapped = new byte[in.getShort()];
        in.get(wrapped);
        byte[] key = keys().unwrap(tenantId, wrapped, keyVersion);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, envelope, in.position(), IV_BYTES));
            c.updateAAD(context(exportId).getBytes(StandardCharsets.UTF_8));
            int start = in.position() + IV_BYTES;
            return new String(c.doFinal(envelope, start, envelope.length - start), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The export passphrase cannot be decrypted (wrong key or tampered)", e);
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
