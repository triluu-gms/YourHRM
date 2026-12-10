package vn.yourhrm.core.internal.infra;

/**
 * Converts a merged DOCX to PDF/A (ADR-0015: a LibreOffice service such as Gotenberg). Optional: without a bean the
 * document service produces the DOCX itself (PO default for Q6 of the 2026-12-07 review: P1 accepts DOCX output;
 * standard documents prefer HTML templates, which render to PDF/A in-process).
 */
public interface DocxPdfConverter {

    /**
     * @param fileName a name ending in {@code .docx}, used by the converter to detect the format
     * @return the PDF bytes
     * @throws ConversionFailedException when the service is unreachable or refuses the file
     */
    byte[] toPdf(byte[] docx, String fileName);

    /** The converter is configured but did not produce a PDF. */
    class ConversionFailedException extends RuntimeException {

        public ConversionFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
