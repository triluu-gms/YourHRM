package vn.yourhrm.saas.internal.domain.lifecycle;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encryption of the tenant export archive (BR-SAAS-018 "encrypted"; NFR-SAAS-019 documented and stable format) in the
 * OpenSSL {@code enc} format, so the customer decrypts it with a standard tool and no YourHRM software:
 *
 * <pre>openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -md sha256 -in export.zip.enc -out export.zip -pass pass:…</pre>
 *
 * Layout: {@code "Salted__"} + 8-byte random salt + AES-256-CBC/PKCS#7 ciphertext; key and IV are the first 48 bytes
 * of PBKDF2-HMAC-SHA256(passphrase, salt, {@value #ITERATIONS}).
 */
public final class ArchiveCipher {

    public static final int ITERATIONS = 200_000;
    public static final String COMMAND = "openssl enc -d -aes-256-cbc -pbkdf2 -iter " + ITERATIONS
            + " -md sha256 -in <file>.zip.enc -out <file>.zip";
    private static final byte[] MAGIC = "Salted__".getBytes(StandardCharsets.US_ASCII);
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private ArchiveCipher() {
    }

    /** A random passphrase of 32 unambiguous characters (~187 bits), in groups of 4 for reading out. */
    public static String newPassphrase() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            if (i > 0 && i % 4 == 0) {
                sb.append('-');
            }
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    /** Encrypts {@code in} to {@code out} (streams; closes neither). */
    public static void encrypt(InputStream in, OutputStream out, String passphrase) throws IOException {
        byte[] salt = new byte[8];
        RANDOM.nextBytes(salt);
        out.write(MAGIC);
        out.write(salt);
        Cipher c = cipher(Cipher.ENCRYPT_MODE, passphrase, salt);
        CipherOutputStream cos = new CipherOutputStream(new NonClosing(out), c);
        in.transferTo(cos);
        cos.close();
    }

    /** Decrypts an archive produced by {@link #encrypt} (tests, support). */
    public static byte[] decrypt(byte[] data, String passphrase) {
        if (data.length < 16 || !Arrays.equals(Arrays.copyOf(data, 8), MAGIC)) {
            throw new IllegalArgumentException("Not an OpenSSL salted archive");
        }
        byte[] salt = Arrays.copyOfRange(data, 8, 16);
        try {
            return cipher(Cipher.DECRYPT_MODE, passphrase, salt).doFinal(data, 16, data.length - 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Wrong passphrase or damaged archive", e);
        }
    }

    private static Cipher cipher(int mode, String passphrase, byte[] salt) {
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyIv = f.generateSecret(new PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 48 * 8))
                    .getEncoded();
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(mode, new SecretKeySpec(keyIv, 0, 32, "AES"), new IvParameterSpec(keyIv, 32, 16));
            return c;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the cipher stream flush its last block without closing the caller's stream. */
    private static final class NonClosing extends OutputStream {

        private final OutputStream out;

        NonClosing(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }

    /** Convenience for small inputs. */
    public static byte[] encrypt(byte[] data, String passphrase) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 48);
        try {
            encrypt(new java.io.ByteArrayInputStream(data), out, passphrase);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }
}
