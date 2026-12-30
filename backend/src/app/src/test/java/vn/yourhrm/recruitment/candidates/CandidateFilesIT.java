package vn.yourhrm.recruitment.candidates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * CV upload through Core's document service, parsing by the stub parser and recruiter confirmation (BR-REC-022, C24);
 * sensitive candidate files (NFR-REC-004).
 */
class CandidateFilesIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment/candidates";

    @Autowired
    DocumentScanResults scanResults;

    @Test
    void aParsedCvChangesTheProfileOnlyAfterTheRecruiterConfirms() throws Exception {
        UUID tenant = FIX.tenant("rec-cv");
        UUID role = FIX.role(tenant, "REC_RECRUITER", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE);
        TestUser rec = FIX.user(tenant, "cv-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(rec, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        String created = mvc.perform(post(BASE).with(as(rec)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Ứng viên mới\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID cand = UUID.fromString(JsonPath.read(created, "$.candidate.id"));

        String cv = """
                SƠ YẾU LÝ LỊCH
                Họ và tên: Lý Thị Hồng
                Ngày sinh: 05/09/1998
                Email: hong.ly@example.vn - Điện thoại: 0987 654 321
                Kỹ năng: Java, SQL, Docker; Tiếng Anh giao tiếp
                """;
        String uploaded = mvc.perform(multipart(BASE + "/" + cand + "/files").file(new MockMultipartFile("file",
                "cv.txt", "text/plain", cv.getBytes(StandardCharsets.UTF_8))).param("fileType", "CV").with(as(rec)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.parseStatus").value("PARSED"))
                .andReturn().getResponse().getContentAsString();
        UUID file = UUID.fromString(JsonPath.read(uploaded, "$.id"));
        assertThat(ADMIN.queryForObject("select parsed_enc is not null from rec.candidate_file where id = ?",
                Boolean.class, file)).isTrue();
        // nothing applied yet
        assertThat(ADMIN.queryForObject("select email_enc is null from rec.candidate where id = ?", Boolean.class,
                cand)).isTrue();

        String proposal = mvc.perform(get(BASE + "/" + cand + "/files/" + file + "/parsed").with(as(rec)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(proposal, "$.parsed.fullName")).isEqualTo("Lý Thị Hồng");
        assertThat(JsonPath.<String>read(proposal, "$.parsed.email")).isEqualTo("hong.ly@example.vn");
        assertThat(JsonPath.<String>read(proposal, "$.parsed.birthDate")).isEqualTo("1998-09-05");
        assertThat(JsonPath.<List<String>>read(proposal, "$.parsed.skills")).contains("java", "sql", "docker");

        mvc.perform(post(BASE + "/" + cand + "/files/" + file + "/confirm").with(as(rec))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"candidateVersion":0,"fields":{"fullName":"Lý Thị Hồng","email":"hong.ly@example.vn",
                         "phone":"0987654321","birthDate":"1998-09-05","skills":["java","sql","docker"]}}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("Lý Thị Hồng"))
                .andExpect(jsonPath("$.phoneMasked").value("••••4321"));
        assertThat(ADMIN.queryForObject("select parse_status from rec.candidate_file where id = ?", String.class,
                file)).isEqualTo("CONFIRMED");

        // a sensitive file needs view_sensitive to upload and to open
        MockMultipartFile healthFile = new MockMultipartFile("file", "health.txt", "text/plain",
                "ok".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart(BASE + "/" + cand + "/files").file(healthFile).param("fileType", "HEALTH_CERT")
                .with(as(rec))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("sensitive-file"));
        UUID hrRole = FIX.role(tenant, "REC_HR", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE, RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE);
        TestUser hr = FIX.user(tenant, "hr-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String health = mvc.perform(multipart(BASE + "/" + cand + "/files").file(healthFile)
                .param("fileType", "HEALTH_CERT").with(as(hr))).andExpect(status().isCreated()).andExpect(jsonPath("$.sensitive").value(true))
                .andExpect(jsonPath("$.parseStatus").value("NONE")).andReturn().getResponse().getContentAsString();
        UUID healthId = UUID.fromString(JsonPath.read(health, "$.id"));
        mvc.perform(get(BASE + "/" + cand + "/files/" + healthId + "/download").with(as(rec)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("sensitive-file"));
        mvc.perform(get(BASE + "/" + cand + "/files").with(as(rec))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    /**
     * D-rec-r2-dev4-06: a file still being antivirus-scanned (Core {@code current_version_no = 0}) shows its latest
     * version (name, media type, size) with scan status PENDING and cannot be downloaded; once CLEAN it shows the
     * current version and opens; an INFECTED file keeps its name and shows INFECTED.
     */
    @Test
    void aFileBeingScannedShowsItsNameAndScanStatus() throws Exception {
        UUID tenant = FIX.tenant("rec-cv-scan");
        UUID role = FIX.role(tenant, "REC_RECRUITER", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE);
        TestUser rec = FIX.user(tenant, "scan-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(rec, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String created = mvc.perform(post(BASE).with(as(rec)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Trần Văn Quét\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID cand = UUID.fromString(JsonPath.read(created, "$.candidate.id"));
        byte[] letter = "Thư xin việc".getBytes(StandardCharsets.UTF_8);

        // the upload answer and the list: pending scan, but name, media type and size are shown
        String up = mvc.perform(multipart(BASE + "/" + cand + "/files").file(new MockMultipartFile("file",
                "thu-xin-viec.txt", "text/plain", letter)).param("fileType", "COVER_LETTER").with(as(rec)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.fileName").value("thu-xin-viec.txt"))
                .andExpect(jsonPath("$.scanStatus").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        UUID file = UUID.fromString(JsonPath.read(up, "$.id"));
        UUID doc = UUID.fromString(JsonPath.read(up, "$.documentId"));
        assertThat(ADMIN.queryForObject("select current_version_no from core.document where id = ?", Integer.class,
                doc)).isZero();
        mvc.perform(get(BASE + "/" + cand + "/files").with(as(rec))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(file.toString()))
                .andExpect(jsonPath("$[0].fileName").value("thu-xin-viec.txt"))
                .andExpect(jsonPath("$[0].mediaType").value("text/plain"))
                .andExpect(jsonPath("$[0].sizeBytes").value(letter.length))
                .andExpect(jsonPath("$[0].scanStatus").value("PENDING"));
        mvc.perform(get(BASE + "/" + cand + "/files/" + file + "/download").with(as(rec)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("document-not-ready"));

        // clean: the current version, downloadable
        scanResults.report(tenant, objectKey(tenant, doc), "CLEAN");
        mvc.perform(get(BASE + "/" + cand + "/files").with(as(rec))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fileName").value("thu-xin-viec.txt"))
                .andExpect(jsonPath("$[0].scanStatus").value("CLEAN"));
        mvc.perform(get(BASE + "/" + cand + "/files/" + file + "/download").with(as(rec)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fileName").value("thu-xin-viec.txt"));

        // infected: still named, INFECTED, never downloadable
        String bad = mvc.perform(multipart(BASE + "/" + cand + "/files").file(new MockMultipartFile("file",
                "bang-cap.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8))).param("fileType", "DEGREE")
                .with(as(rec))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID badDoc = UUID.fromString(JsonPath.read(bad, "$.documentId"));
        scanResults.report(tenant, objectKey(tenant, badDoc), "INFECTED");
        String list = mvc.perform(get(BASE + "/" + cand + "/files").with(as(rec))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(list, "$[?(@.fileName == 'bang-cap.txt')].scanStatus"))
                .containsExactly("INFECTED");
        mvc.perform(get(BASE + "/" + cand + "/files/" + JsonPath.read(bad, "$.id") + "/download").with(as(rec)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("document-not-ready"));
    }

    private String objectKey(UUID tenant, UUID documentId) {
        return ADMIN.queryForObject("select object_key from core.document_version where tenant_id = ? and document_id = ?",
                String.class, tenant, documentId);
    }
}
