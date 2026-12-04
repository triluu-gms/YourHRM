package vn.yourhrm.payroll.internal.infra.payslip;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;

/**
 * PDF operations on payslips with PDFBox (in memory, nothing written to disk):
 * <ul>
 *   <li>{@link #encrypt}: AES-256 password protection of the e-mailed payslip (US-PAY-096, R2-17): the user password
 *       is the employee's own; the owner password is random and discarded, so nobody can lift the protection; printing
 *       and copying stay allowed to whoever opens it;</li>
 *   <li>{@link #merge}: one unencrypted PDF of several payslips, for a print batch (US-PAY-097).</li>
 * </ul>
 */
public final class PayslipPdf {

    public static final int KEY_LENGTH = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PayslipPdf() {
    }

    /** The PDF protected with {@code password} (AES-256). */
    public static byte[] encrypt(byte[] pdf, String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("A password is required");
        }
        byte[] owner = new byte[32];
        RANDOM.nextBytes(owner);
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            AccessPermission perms = new AccessPermission();
            perms.setCanModify(false);
            perms.setCanModifyAnnotations(false);
            perms.setCanFillInForm(false);
            perms.setCanAssembleDocument(false);
            StandardProtectionPolicy policy = new StandardProtectionPolicy(HexFormat.of().formatHex(owner), password,
                    perms);
            policy.setEncryptionKeyLength(KEY_LENGTH);
            policy.setPreferAES(true);
            doc.protect(policy);
            return save(doc);
        } catch (IOException e) {
            throw new UncheckedIOException("The payslip PDF could not be encrypted", e);
        }
    }

    /** One PDF of all the given PDFs, in order (unencrypted). */
    public static byte[] merge(List<byte[]> pdfs) {
        if (pdfs.isEmpty()) {
            throw new IllegalArgumentException("Nothing to merge");
        }
        PDFMergerUtility merger = new PDFMergerUtility();
        try (PDDocument out = new PDDocument()) {
            for (byte[] pdf : pdfs) {
                try (PDDocument part = Loader.loadPDF(pdf)) {
                    merger.appendDocument(out, part);
                }
            }
            return save(out);
        } catch (IOException e) {
            throw new UncheckedIOException("The payslips could not be merged", e);
        }
    }

    /** Number of pages, for checks. */
    public static int pages(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return doc.getNumberOfPages();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] save(PDDocument doc) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }
}
