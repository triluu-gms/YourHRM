package vn.yourhrm.payroll.internal.infra.payslip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.junit.jupiter.api.Test;

class PayslipPdfTest {

    static byte[] pdf(int pages) throws Exception {
        try (PDDocument d = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                d.addPage(new PDPage());
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            d.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void encryptsWithAes256AndTheEmployeesPasswordOnly() throws Exception {
        byte[] enc = PayslipPdf.encrypt(pdf(1), "Sóng-biển#2027");
        assertThatThrownBy(() -> Loader.loadPDF(enc)).isInstanceOf(InvalidPasswordException.class);
        assertThatThrownBy(() -> Loader.loadPDF(enc, "wrong-password")).isInstanceOf(InvalidPasswordException.class);
        try (PDDocument d = Loader.loadPDF(enc, "Sóng-biển#2027")) {
            assertThat(d.isEncrypted()).isTrue();
            assertThat(d.getEncryption().getLength()).isEqualTo(256);
            assertThat(d.getEncryption().getVersion()).isEqualTo(5); // AES-256 (PDF 2.0 / ISO 32000-2 security handler)
            assertThat(d.getCurrentAccessPermission().isOwnerPermission()).isFalse();
            assertThat(d.getCurrentAccessPermission().canPrint()).isTrue();
            assertThat(d.getNumberOfPages()).isEqualTo(1);
        }
        assertThatThrownBy(() -> PayslipPdf.encrypt(pdf(1), "")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mergesPayslipsIntoOneUnencryptedPdf() throws Exception {
        byte[] merged = PayslipPdf.merge(List.of(pdf(1), pdf(2), pdf(1)));
        assertThat(PayslipPdf.pages(merged)).isEqualTo(4);
        try (PDDocument d = Loader.loadPDF(merged)) {
            assertThat(d.isEncrypted()).isFalse();
        }
        assertThatThrownBy(() -> PayslipPdf.merge(List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
