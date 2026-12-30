package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;

/**
 * The candidate uploads pre-boarding scans through the portal (D-rec-dev4-03, BR-REC-048, C-02): stored through Core's
 * trusted upload as REC_CANDIDATE_SENSITIVE owned by the candidate, validated and queued for the antivirus scan,
 * limited per checklist item (files, size, media types), linked to the item; HR verifies only clean scans.
 */
class PortalScanIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    static final byte[] PNG = png(1000);
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Autowired
    DocumentScanResults scanResults;

    HiringFixtures.World world(String slug) {
        return rec.world(slug, RecruitmentPermissions.PREBOARDING_VIEW, RecruitmentPermissions.PREBOARDING_VERIFY,
                RecruitmentPermissions.PREBOARDING_CONFIG);
    }

    @Test
    void theCandidateUploadsScansWithinTheItemsLimitsAndHrVerifiesCleanOnes() throws Exception {
        HiringFixtures.World w = world("rec-scan-flow");
        HiringFixtures.Hiring h = rec.accepted(w, "Nguyễn Thị An");
        // CCCD: 2 scans of at most 2 KB, PDF or PNG
        mvc.perform(put(BASE + "/preboarding-item-types/CCCD").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"nameVi":"Căn cước công dân","valueKind":"CCCD","handoffGroup":"PERSON",
                         "requiresDocument":true,"mandatory":true,"sensitive":true,"sortOrder":10,
                         "scanMaxFiles":2,"scanMaxBytes":2048,"scanMediaTypes":["application/pdf","image/png"]}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.scanMaxFiles").value(2))
                .andExpect(jsonPath("$.scanMaxBytes").value(2048));
        mvc.perform(put(BASE + "/preboarding-item-types/CCCD").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"nameVi":"Căn cước công dân","valueKind":"CCCD","handoffGroup":"PERSON",
                         "requiresDocument":true,"scanMediaTypes":["application/msword"]}"""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-scan-media-type"));
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        String session = session(w, h);

        // limits: media type, size, an item without scan, content that is not what it claims
        upload("CCCD", session, "cccd.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("media-type-not-allowed"));
        upload("CCCD", session, "big.png", "image/png", png(3000))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("file-too-large"));
        upload("TAX_CODE", session, "mst.png", "image/png", PNG)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("scan-not-expected"));
        upload("CCCD", session, "fake.png", "image/png", "%PDF-1.4 not a png".getBytes(StandardCharsets.US_ASCII))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("file-type-mismatch"));
        upload("CCCD", "not-a-token", "cccd.png", "image/png", PNG).andExpect(status().isUnauthorized());

        // two scans, the third is refused
        session = JsonPath.read(body(upload("CCCD", session, "cccd-front.png", "image/png", PNG)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.itemStatus").value("SUBMITTED"))
                .andExpect(jsonPath("$.maxFiles").value(2))
                .andExpect(jsonPath("$.scans[0].scanStatus").value("PENDING"))), "$.session");
        session = JsonPath.read(body(upload("CCCD", session, "cccd-back.pdf", "application/pdf",
                "%PDF-1.4 back".getBytes(StandardCharsets.US_ASCII)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.scans.length()").value(2))), "$.session");
        upload("CCCD", session, "cccd-3.png", "image/png", PNG).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("scan-limit-reached"));

        // stored as sensitive candidate files, owner rec.candidate, scan queued, item points at the last scan
        assertThat(ADMIN.queryForList("""
                select f.file_type || ':' || f.is_sensitive || ':' || d.document_type_code || ':' || d.owner_entity_type
                  from rec.candidate_file f join core.document d on d.tenant_id = f.tenant_id and d.id = f.document_id
                 where f.tenant_id = ? and f.candidate_id = ?""", String.class, w.tenant(), h.candidate()))
                .containsOnly("ID_SCAN:true:REC_CANDIDATE_SENSITIVE:rec.candidate").hasSize(2);
        List<String> keys = ADMIN.queryForList("""
                select v.object_key from core.document_version v
                  join rec.preboarding_item_document p on p.tenant_id = v.tenant_id and p.document_id = v.document_id
                 where v.tenant_id = ? order by p.created_at""", String.class, w.tenant());
        assertThat(keys).hasSize(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.preboarding_item i
                  join rec.preboarding_item_document p on p.tenant_id = i.tenant_id and p.document_id = i.document_id
                 where i.tenant_id = ? and i.application_id = ? and i.item_type_code = 'CCCD'""", Long.class,
                w.tenant(), h.application())).isEqualTo(1L);

        // HR: sees the scans, verifies only once every scan is clean
        String checklist = body(mvc.perform(get(BASE + "/applications/" + h.application() + "/preboarding")
                .with(as(w.hr()))).andExpect(status().isOk()));
        UUID cccd = PreboardingIT.item(checklist, "CCCD");
        mvc.perform(get(BASE + "/applications/" + h.application() + "/preboarding/items/CCCD/scans")
                .with(as(w.hr()))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].uploadedVia").value("PORTAL"));
        mvc.perform(post(BASE + "/preboarding-items/" + cccd + "/verify").with(as(w.hr())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("scan-not-clean"));
        scanResults.report(w.tenant(), keys.get(0), "CLEAN");
        scanResults.report(w.tenant(), keys.get(1), "INFECTED");
        mvc.perform(post(BASE + "/preboarding-items/" + cccd + "/verify").with(as(w.hr())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("scan-not-clean"));

        // HR rejects: the candidate starts a fresh set
        mvc.perform(post(BASE + "/preboarding-items/" + cccd + "/reject").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Ảnh mờ\"}")).andExpect(status().isOk());
        session = JsonPath.read(body(upload("CCCD", session, "cccd-new.png", "image/png", PNG)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.scans.length()").value(1))), "$.session");
        String fresh = ADMIN.queryForObject("""
                select v.object_key from core.document_version v
                  join rec.preboarding_item_document p on p.tenant_id = v.tenant_id and p.document_id = v.document_id
                 where v.tenant_id = ? and p.removed_at is null""", String.class, w.tenant());
        scanResults.report(w.tenant(), fresh, "CLEAN");
        mvc.perform(post(BASE + "/preboarding-items/" + cccd + "/verify").with(as(w.hr())))
                .andExpect(status().isOk());

        // audited: every portal access (operation UPLOAD_SCAN) and every stored scan, without the file names
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'PORTAL_ACCESS'
                   and change->>'operation' = 'UPLOAD_SCAN' and change->>'outcome' = 'GRANTED'""", Long.class,
                w.tenant())).isGreaterThanOrEqualTo(4L);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'UPLOAD'
                   and object_type = 'preboarding_item' and change->>'channel' = 'candidate-portal'""", Long.class,
                w.tenant())).isEqualTo(3L);
    }

    @Test
    void noUploadOnAVerifiedItemOrAClosedChecklist() throws Exception {
        HiringFixtures.World w = world("rec-scan-closed");
        HiringFixtures.Hiring h = rec.accepted(w, "Trần Văn Bình");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        String session = session(w, h);
        ADMIN.update("""
                update rec.preboarding_item set status = 'WAIVED' where tenant_id = ? and application_id = ?
                   and item_type_code = 'HEALTH_CERT'""", w.tenant(), h.application());
        upload("HEALTH_CERT", session, "health.png", "image/png", PNG).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("item-closed"));
        ADMIN.update("update rec.application set preboarding_status = 'WAIVED' where tenant_id = ? and id = ?",
                w.tenant(), h.application());
        upload("DEGREE", session, "degree.png", "image/png", PNG).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("checklist-not-open"));
        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate_file where tenant_id = ?", Long.class,
                w.tenant())).as("nothing stored for a refused upload").isZero();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    String session(HiringFixtures.World w, HiringFixtures.Hiring h) throws Exception {
        String link = JsonPath.read(body(mvc.perform(post(BASE + "/applications/" + h.application()
                + "/preboarding/portal-link").with(as(w.hr()))).andExpect(status().isOk())), "$.link");
        return JsonPath.read(body(mvc.perform(post(BASE + "/portal/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + link + "\"}")).andExpect(status().isOk())), "$.session");
    }

    ResultActions upload(String item, String token, String name, String media, byte[] content) throws Exception {
        return mvc.perform(multipart(BASE + "/portal/preboarding/items/" + item + "/scans")
                .file(new MockMultipartFile("file", name, media, content)).param("token", token));
    }

    static byte[] png(int size) {
        byte[] b = new byte[size];
        Arrays.fill(b, (byte) 7);
        byte[] head = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(head, 0, b, 0, head.length);
        return b;
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
