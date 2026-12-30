package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The servlet multipart limit of the whole application (application.yml {@code spring.servlet.multipart}: 20MB per
 * file, 40MB per request, D-rec-r2-dev4-04 / D-rec-r3-dev4-01), through a REAL Tomcat: MockMvc does not apply the
 * servlet limits, so every other upload test would pass with any servlet limit.
 * <ul>
 *   <li>A 12MB Core document (tenant setting {@code core.document.max_upload_mb} at its default 20) is accepted: it was
 *       refused with 413 under the old 10MB servlet limit. A lower tenant setting still refuses it with Core's 422.</li>
 *   <li>Recruitment's own limits below the servlet limit still answer with their 422: a 12MB candidate portal scan
 *       ({@code file-too-large}, item limit) and a 12MB career-site CV ({@code cv-too-large}, 10MB).</li>
 *   <li>A 21MB file and a 3 x 15MB request are refused with 413 {@code upload-too-large} (RFC 9457 problem) whose
 *       {@code maxUploadBytes} is the limit exceeded (20MB per file, 40MB per request).</li>
 * </ul>
 * Request bodies are generated while they are sent (fixed Content-Length), never held in memory.
 *
 * <p>Same properties as {@link IntegrationTest}, plus a random port (its own Spring context) and a test
 * {@link JwtDecoder} for the bearer tokens of the real HTTP requests ({@link #bearer}). Tagged {@code real-server}:
 * runs in its own JVM ({@code :app:realServerTest}), because this extra context does not fit the shared test heap
 * next to the cached ones.
 */
@Tag("real-server")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/unused-in-tests",
        "spring.datasource.hikari.maximum-pool-size=5",
        "yhrm.people.datasource.maximum-pool-size=5",
        "yhrm.attendance.datasource.maximum-pool-size=3",
        "yhrm.payroll.datasource.maximum-pool-size=3",
        "yhrm.recruitment.datasource.maximum-pool-size=2",
        "yhrm.recruitment.captcha.adapter=stub",
        "yhrm.saas.datasource.maximum-pool-size=3",
        "yhrm.saas.lps.enabled=false",
        "yhrm.saas.entitlements.enabled=false",
        "yhrm.saas.entitlements.ttl=0s",
        "yhrm.saas.maintenance.enabled=false",
        "yhrm.saas.platform-datasource.maximum-pool-size=2",
        "yhrm.saas.relay-datasource.maximum-pool-size=2",
        "yhrm.bus.enabled=false",
        "yhrm.bus.max-attempts=3",
        "yhrm.bus.backoff=0s",
        "yhrm.platform.jwt.issuer-uri=" + IntegrationTest.OPERATOR_ISSUER,
        "yhrm.attendance.jobs.enabled=false",
        "yhrm.core.jobs.enabled=false",
        "yhrm.people.jobs.enabled=false",
        "yhrm.authz.cache-ttl=60s",
        "yhrm.saas.identity.provider=in-memory",
        "yhrm.saas.golive.locks.enabled=false",
        "yhrm.saas.mail.enabled=false"
})
class UploadLimitIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    static final long MB = 1024 * 1024;
    static final byte[] PDF_HEAD = "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII);
    static final byte[] PNG_HEAD = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    /**
     * Bearer tokens for the real HTTP requests: {@code <identityId>_<tenantId>}, read as a JWT with the same claims as
     * {@link IntegrationTest#as} (MockMvc's {@code jwt()} does not reach a real server). Replaces Boot's JWKS decoder.
     */
    @TestConfiguration
    static class TestBearerTokens {
        @Bean
        JwtDecoder testJwtDecoder() {
            return token -> {
                String[] p = token.split("_");
                if (p.length != 2) {
                    throw new BadJwtException("not a test token");
                }
                Instant now = Instant.now();
                return Jwt.withTokenValue(token).header("alg", "none").subject(p[0]).claim("tenant_id", p[1])
                        .issuedAt(now).expiresAt(now.plusSeconds(600)).build();
            };
        }
    }

    @LocalServerPort
    int port;

    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void coreDocumentsUpToTwentyMegabytesPassAndTheTenantLimitStillApplies() throws Exception {
        UUID tenant = FIX.tenant("upload-core");
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");

        // 12MB: over the old 10MB servlet limit, within Core's default tenant setting (20MB): stored
        HttpResponse<String> ok = coreUpload(owner, le, 12 * MB);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(201);
        assertThat((String) JsonPath.read(ok.body(), "$.status")).isEqualTo("PENDING_SCAN");
        assertThat(ADMIN.queryForObject("""
                select v.size_bytes from core.document_version v where v.tenant_id = ?""", Long.class, tenant))
                .isEqualTo(12 * MB);

        // the tenant lowers its limit to 5MB: Core's own 422, the servlet lets the file through
        mvc.perform(put("/api/v1/core/settings/core.document.max_upload_mb").with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"level\":\"TENANT\",\"value\":5}"))
                .andExpect(status().isOk());
        HttpResponse<String> overTenant = coreUpload(owner, le, 12 * MB);
        assertThat(overTenant.statusCode()).as(overTenant.body()).isEqualTo(422);
        assertThat((String) JsonPath.read(overTenant.body(), "$.code")).isEqualTo("file-too-large");
        assertThat(((Number) JsonPath.read(overTenant.body(), "$.limitBytes")).longValue()).isEqualTo(5 * MB);
    }

    @Test
    void recruitmentLimitsStillApplyBelowTheServletLimitAndLargerUploadsGetA413Problem() throws Exception {
        HiringFixtures.World w = rec.world("rec-upload-limit", RecruitmentPermissions.PREBOARDING_VIEW,
                RecruitmentPermissions.PREBOARDING_VERIFY, RecruitmentPermissions.PREBOARDING_CONFIG,
                RecruitmentPermissions.CAREER_SITE_SERVE);
        HiringFixtures.Hiring h = rec.accepted(w, "Lê Văn Cường");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        String session = session(w, h);

        // 2MB: over Spring's 1MB default, within the item's default 5MB: stored
        HttpResponse<String> ok = scanUpload(session, 2 * MB);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(201);
        session = JsonPath.read(ok.body(), "$.session");

        // 21MB file: over max-file-size, refused before the module sees it
        HttpResponse<String> tooBig = scanUpload(session, 21 * MB);
        assertThat(tooBig.statusCode()).as(tooBig.body()).isEqualTo(413);
        assertThat(tooBig.headers().firstValue("Content-Type")).hasValueSatisfying(
                ct -> assertThat(ct).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat((String) JsonPath.read(tooBig.body(), "$.code")).isEqualTo("upload-too-large");
        assertThat((Integer) JsonPath.read(tooBig.body(), "$.status")).isEqualTo(413);
        assertThat(((Number) JsonPath.read(tooBig.body(), "$.maxUploadBytes")).longValue()).isEqualTo(20 * MB);

        // 3 x 15MB = 45MB: every file within max-file-size, the request over max-request-size
        HttpResponse<String> tooMany = scanUpload(session, 15 * MB, 15 * MB, 15 * MB);
        assertThat(tooMany.statusCode()).as(tooMany.body()).isEqualTo(413);
        assertThat((String) JsonPath.read(tooMany.body(), "$.code")).isEqualTo("upload-too-large");
        assertThat(((Number) JsonPath.read(tooMany.body(), "$.maxUploadBytes")).longValue()).isEqualTo(40 * MB);

        // 12MB scan: through the servlet, over the item's own limit: recruitment's 422
        HttpResponse<String> overItem = scanUpload(session, 12 * MB);
        assertThat(overItem.statusCode()).as(overItem.body()).isEqualTo(422);
        assertThat((String) JsonPath.read(overItem.body(), "$.code")).isEqualTo("file-too-large");

        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate_file where tenant_id = ?", Long.class,
                w.tenant())).as("nothing stored for a refused upload").isEqualTo(1L);

        // 12MB career-site CV: through the servlet, over the 10MB CV limit (NFR-REC-003): recruitment's 422
        UUID opening = rec.requisition(w, 1)[1];
        ADMIN.update("""
                insert into rec.job_posting (tenant_id, job_opening_id, channel, status, publish_at)
                values (?, ?, 'CAREER_SITE', 'PUBLISHED', now())""", w.tenant(), opening);
        String form = """
                {"familyName":"Nguyễn","givenName":"An","fullName":"Nguyễn Văn An","email":"an@example.test",
                 "consent":true,"consentNoticeVersion":"2026-01","captchaToken":"ok"}""";
        HttpResponse<String> cv = send(BASE + "/career-site/jobs/" + opening + "/apply", bearer(w.hr()), List.of(
                Part.text("application", MediaType.APPLICATION_JSON_VALUE, form),
                Part.file("cv", "cv.pdf", "application/pdf", PDF_HEAD, 12 * MB)));
        assertThat(cv.statusCode()).as(cv.body()).isEqualTo(422);
        assertThat((String) JsonPath.read(cv.body(), "$.code")).isEqualTo("cv-too-large");
    }

    // ------------------------------------------------------------------------------------------------ helpers

    String session(HiringFixtures.World w, HiringFixtures.Hiring h) throws Exception {
        String link = JsonPath.read(mvc.perform(post(BASE + "/applications/" + h.application()
                + "/preboarding/portal-link").with(as(w.hr()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.link");
        return JsonPath.read(mvc.perform(post(BASE + "/portal/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + link + "\"}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.session");
    }

    static String bearer(TestUser user) {
        return user.identityId() + "_" + user.tenantId();
    }

    /** Portal scan upload of item DEGREE (public endpoint, token in the body): one PNG {@code file} part per size. */
    HttpResponse<String> scanUpload(String token, long... sizes) throws Exception {
        List<Part> parts = new ArrayList<>(List.of(Part.text("token", null, token)));
        for (int i = 0; i < sizes.length; i++) {
            parts.add(Part.file("file", "scan-" + i + ".png", "image/png", PNG_HEAD, sizes[i]));
        }
        return send(BASE + "/portal/preboarding/items/DEGREE/scans", null, parts);
    }

    /** Core document upload, type EVIDENCE owned by legal entity {@code le}, a PDF of {@code size} bytes. */
    HttpResponse<String> coreUpload(TestUser user, UUID le, long size) throws Exception {
        return send("/api/v1/core/documents", bearer(user), List.of(
                Part.text("documentTypeCode", null, "EVIDENCE"),
                Part.text("ownerEntityId", null, le.toString()),
                Part.text("legalEntityId", null, le.toString()),
                Part.file("file", "evidence.pdf", "application/pdf", PDF_HEAD, size)));
    }

    /** A form field ({@code head} = its value) or a file of {@code size} bytes: {@code head}, then filler bytes. */
    record Part(String name, String fileName, String contentType, byte[] head, long size) {
        static Part text(String name, String contentType, String value) {
            byte[] v = value.getBytes(StandardCharsets.UTF_8);
            return new Part(name, null, contentType, v, v.length);
        }

        static Part file(String name, String fileName, String contentType, byte[] head, long size) {
            return new Part(name, fileName, contentType, head, size);
        }
    }

    /**
     * A real HTTP multipart POST. The body is generated while it is sent, with an exact Content-Length (Tomcat then
     * refuses an oversized request up front), so even a 45MB request costs no heap.
     */
    HttpResponse<String> send(String path, String bearer, List<Part> parts) throws Exception {
        String boundary = "yhrm-" + UUID.randomUUID();
        List<byte[]> heads = new ArrayList<>();
        long length = 0;
        for (Part p : parts) {
            byte[] h = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + p.name() + "\""
                    + (p.fileName() == null ? "" : "; filename=\"" + p.fileName() + "\"") + "\r\n"
                    + (p.contentType() == null ? "" : "Content-Type: " + p.contentType() + "\r\n") + "\r\n")
                    .getBytes(StandardCharsets.UTF_8);
            heads.add(h);
            length += h.length + p.size() + 2;
        }
        byte[] tail = ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        length += tail.length;
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream(() -> {
                    List<InputStream> pieces = new ArrayList<>();
                    for (int i = 0; i < parts.size(); i++) {
                        pieces.add(new ByteArrayInputStream(heads.get(i)));
                        pieces.add(new Generated(parts.get(i).head(), parts.get(i).size()));
                        pieces.add(new ByteArrayInputStream(new byte[] {'\r', '\n'}));
                    }
                    pieces.add(new ByteArrayInputStream(tail));
                    return new SequenceInputStream(Collections.enumeration(pieces));
                }), length));
        if (bearer != null) {
            req.header("Authorization", "Bearer " + bearer);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** {@code size} bytes: {@code head}, then the filler byte 7. */
    static final class Generated extends InputStream {
        private final byte[] head;
        private final long size;
        private long pos;

        Generated(byte[] head, long size) {
            this.head = head;
            this.size = size;
        }

        @Override
        public int read() {
            if (pos >= size) {
                return -1;
            }
            int b = pos < head.length ? head[(int) pos] & 0xFF : 7;
            pos++;
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) {
            if (pos >= size) {
                return -1;
            }
            int n = (int) Math.min(len, size - pos);
            Arrays.fill(buf, off, off + n, (byte) 7);
            for (int i = 0; i < n && pos + i < head.length; i++) {
                buf[off + i] = head[(int) (pos + i)];
            }
            pos += n;
            return n;
        }
    }
}
