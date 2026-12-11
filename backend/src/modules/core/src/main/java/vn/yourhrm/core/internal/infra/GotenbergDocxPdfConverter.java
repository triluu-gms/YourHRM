package vn.yourhrm.core.internal.infra;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * DOCX to PDF/A-2b through a Gotenberg service ({@code POST /forms/libreoffice/convert}, ADR-0015). Off by default:
 * the bean exists only when {@code yhrm.documents.gotenberg.url} is set (e.g. {@code http://gotenberg:3000}), so the
 * dev environment needs no extra container. Without it the template service falls back to DOCX output.
 */
@Component
@ConditionalOnProperty(name = "yhrm.documents.gotenberg.url")
public class GotenbergDocxPdfConverter implements DocxPdfConverter {

    private static final Logger log = LoggerFactory.getLogger(GotenbergDocxPdfConverter.class);
    static final String PATH = "/forms/libreoffice/convert";

    private final URI endpoint;
    private final Duration timeout;
    private final HttpClient http;

    public GotenbergDocxPdfConverter(@Value("${yhrm.documents.gotenberg.url}") String baseUrl,
            @Value("${yhrm.documents.gotenberg.timeout-seconds:30}") long timeoutSeconds) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.endpoint = URI.create(base + PATH);
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        log.info("DOCX to PDF conversion through Gotenberg at {}", base);
    }

    @Override
    public byte[] toPdf(byte[] docx, String fileName) {
        String boundary = "yhrm-" + UUID.randomUUID();
        byte[] body = multipart(boundary, docx, safeName(fileName));
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new ConversionFailedException("The document converter is unreachable: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConversionFailedException("Interrupted while converting the document", e);
        }
        byte[] pdf = response.body();
        if (response.statusCode() != 200 || pdf == null || pdf.length < 5
                || !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            throw new ConversionFailedException("The document converter answered " + response.statusCode(), null);
        }
        return pdf;
    }

    /** The DOCX as form field {@code files} and PDF/A-2b output (archival, like the HTML engine). */
    static byte[] multipart(String boundary, byte[] docx, String fileName) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(docx.length + 512);
        String crlf = "\r\n";
        write(out, "--" + boundary + crlf
                + "Content-Disposition: form-data; name=\"pdfa\"" + crlf + crlf + "PDF/A-2b" + crlf);
        write(out, "--" + boundary + crlf
                + "Content-Disposition: form-data; name=\"files\"; filename=\"" + fileName + "\"" + crlf
                + "Content-Type: application/vnd.openxmlformats-officedocument.wordprocessingml.document" + crlf + crlf);
        out.writeBytes(docx);
        write(out, crlf + "--" + boundary + "--" + crlf);
        return out.toByteArray();
    }

    /** ASCII only, no quotes or path: Gotenberg needs just the extension. */
    static String safeName(String fileName) {
        String base = fileName == null ? "" : fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        return base.toLowerCase().endsWith(".docx") ? base : "document.docx";
    }

    private static void write(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }
}
