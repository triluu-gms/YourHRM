package vn.yourhrm.saas.internal.infra.integration;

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

/**
 * Envelope encryption of the integration secrets SaaS must be able to use again (webhook signing secrets, connector
 * and messaging provider credentials: BR-SAAS-058/066/068, ADR-0026): a fresh data key of the tenant's keyring per
 * value ({@link DataKeys}), AES-256-GCM with a random 96-bit IV and {@code context} (table/row/column) as associated
 * data. Same self-describing envelope as Core's: {@code [format=1][key version][wrapped length][wrapped key][IV][ct]}.
 * Plain values never reach logs, events or exceptions.
 */
@Component
public class SecretEnvelope {

    private static final byte FORMAT = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final ObjectProvider<DataKeys> dataKeys;
    private final SecureRandom random = new SecureRandom();

    public SecretEnvelope(ObjectProvider<DataKeys> dataKeys) {
        this.dataKeys = dataKeys;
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
