package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;

/**
 * The servlet multipart limit of the whole application (D-rec-r2-dev4-04, application.yml
 * {@code spring.servlet.multipart}: 10MB per file, 20MB per request), through a REAL Tomcat: MockMvc does not apply
 * the servlet limits, so every other upload test would pass with Spring's 1MB default. Uses the candidate portal scan
 * upload (public endpoint, token in the multipart body). A 2MB scan is accepted end to end; a file over 10MB and a
 * request over 20MB are refused with 413 {@code upload-too-large} (RFC 9457 problem), not a 500.
 *
 * <p>Same properties as {@link IntegrationTest}, plus a random port (its own Spring context). Tagged
 * {@code real-server}: runs in its own JVM ({@code :app:realServerTest}), because this extra context does not fit the
 * shared test heap next to the cached ones.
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
    static final int MB = 1024 * 1024;

    @LocalServerPort
    int port;

    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void uploadsUpToTenMegabytesPassTheServletAndLargerOnesGetA413Problem() throws Exception {
        HiringFixtures.World w = rec.world("rec-upload-limit", RecruitmentPermissions.PREBOARDING_VIEW,
                RecruitmentPermissions.PREBOARDING_VERIFY, RecruitmentPermissions.PREBOARDING_CONFIG);
        HiringFixtures.Hiring h = rec.accepted(w, "Lê Văn Cường");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        String session = session(w, h);

        // 2MB: over Spring's 1MB default, within the item's default 5MB: stored
        HttpResponse<String> ok = upload("DEGREE", session, PortalScanIT.png(2 * MB));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(201);
        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate_file where tenant_id = ?", Long.class,
                w.tenant())).isEqualTo(1L);
        session = JsonPath.read(ok.body(), "$.session");

        // 11MB file: over max-file-size, refused before the module sees it
        HttpResponse<String> tooBig = upload("DEGREE", session, PortalScanIT.png(11 * MB));
        assertThat(tooBig.statusCode()).as(tooBig.body()).isEqualTo(413);
        assertThat(tooBig.headers().firstValue("Content-Type")).hasValueSatisfying(
                ct -> assertThat(ct).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE));
        assertThat((String) JsonPath.read(tooBig.body(), "$.code")).isEqualTo("upload-too-large");
        assertThat((Integer) JsonPath.read(tooBig.body(), "$.status")).isEqualTo(413);

        // 3 x 7MB = 21MB: every file within max-file-size, the request over max-request-size
        HttpResponse<String> tooMany = upload("DEGREE", session, PortalScanIT.png(7 * MB),
                PortalScanIT.png(7 * MB), PortalScanIT.png(7 * MB));
        assertThat(tooMany.statusCode()).as(tooMany.body()).isEqualTo(413);
        assertThat((String) JsonPath.read(tooMany.body(), "$.code")).isEqualTo("upload-too-large");

        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate_file where tenant_id = ?", Long.class,
                w.tenant())).as("nothing stored for a refused upload").isEqualTo(1L);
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

    /** A real HTTP multipart POST to the portal scan upload: field {@code token}, one {@code file} part per content. */
    HttpResponse<String> upload(String item, String token, byte[]... files) throws Exception {
        String boundary = "yhrm-" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"token\"\r\n\r\n" + token
                + "\r\n").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < files.length; i++) {
            body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"scan-"
                    + i + ".png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.writeBytes(files[i]);
            body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + BASE + "/portal/preboarding/items/" + item + "/scans"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
