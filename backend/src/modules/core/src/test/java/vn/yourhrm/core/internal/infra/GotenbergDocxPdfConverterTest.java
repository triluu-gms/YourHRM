package vn.yourhrm.core.internal.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The config-gated Gotenberg adapter (BR-CORE-102, ADR-0015) against a stub HTTP server; no container needed. */
class GotenbergDocxPdfConverterTest {

    private static final byte[] DOCX = {'P', 'K', 3, 4, 1, 2, 3};
    private HttpServer server;

    private String start(int status, byte[] answer, AtomicReference<String> seen) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + "\n"
                    + exchange.getRequestHeaders().getFirst("Content-Type") + "\n"
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            seen.set(request);
            exchange.sendResponseHeaders(status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsTheDocxToTheLibreOfficeRouteAndAsksForPdfA() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        byte[] pdf = "%PDF-1.7 converted".getBytes(StandardCharsets.US_ASCII);
        String url = start(200, pdf, seen);
        GotenbergDocxPdfConverter c = new GotenbergDocxPdfConverter(url, 5);

        assertThat(c.toPdf(DOCX, "Hợp đồng \"x\".docx")).isEqualTo(pdf);
        String request = seen.get();
        assertThat(request).startsWith("POST /forms/libreoffice/convert\nmultipart/form-data; boundary=yhrm-");
        assertThat(request).contains("name=\"pdfa\"\r\n\r\nPDF/A-2b")
                .contains("name=\"files\"; filename=\"H_p___ng__x_.docx\"")
                .contains(new String(DOCX, StandardCharsets.ISO_8859_1));
    }

    @Test
    void aRefusalOrANonPdfAnswerOrAnUnreachableServiceIsAConversionFailure() throws Exception {
        String url = start(500, "boom".getBytes(), new AtomicReference<>());
        assertThatThrownBy(() -> new GotenbergDocxPdfConverter(url, 5).toPdf(DOCX, "a.docx"))
                .isInstanceOf(DocxPdfConverter.ConversionFailedException.class).hasMessageContaining("500");
        stop();
        String html = start(200, "<html>".getBytes(), new AtomicReference<>());
        assertThatThrownBy(() -> new GotenbergDocxPdfConverter(html, 5).toPdf(DOCX, "a.docx"))
                .isInstanceOf(DocxPdfConverter.ConversionFailedException.class);
        int port = server.getAddress().getPort();
        stop();
        server = null;
        assertThatThrownBy(() -> new GotenbergDocxPdfConverter("http://127.0.0.1:" + port, 2)
                .toPdf(DOCX, "a.docx")).isInstanceOf(DocxPdfConverter.ConversionFailedException.class)
                .hasMessageContaining("unreachable");
    }

    @Test
    void theAdapterExistsOnlyWhenItsUrlIsConfigured() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(GotenbergDocxPdfConverter.class);
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(DocxPdfConverter.class));
        runner.withPropertyValues("yhrm.documents.gotenberg.url=http://gotenberg:3000")
                .run(ctx -> assertThat(ctx).hasSingleBean(DocxPdfConverter.class));
    }

    @Test
    void fileNamesAreReducedToSafeDocxNames() {
        assertThat(GotenbergDocxPdfConverter.safeName("../a b.DOCX")).isEqualTo(".._a_b.DOCX");
        assertThat(GotenbergDocxPdfConverter.safeName("x.pdf")).isEqualTo("document.docx");
        assertThat(GotenbergDocxPdfConverter.safeName(null)).isEqualTo("document.docx");
    }
}
