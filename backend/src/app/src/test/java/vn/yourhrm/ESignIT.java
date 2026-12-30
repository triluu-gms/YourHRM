package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import vn.yourhrm.core.internal.application.ESignService;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestESignatureProvider;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestObjectStorage;

/** BR-CORE-103: e-signature through the provider port, signed file as a new version with evidence. */
class ESignIT extends IntegrationTest {

    private static final String SIGNERS = """
            {"signers":[{"name":"Nguyễn Văn A","email":"a@test.local"},{"name":"Trần Thị B","email":"b@test.local"}],
             "message":"Vui lòng ký"}""";

    @Autowired
    ESignService esign;

    private UUID pdfDocument(UUID tenant, UUID le, String mediaType) {
        UUID id = UUID.randomUUID();
        String key = tenant + "/core/2026/" + id;
        ADMIN.update("""
                insert into core.document (tenant_id, id, owner_module, owner_entity_type, owner_entity_id, legal_entity_id,
                       document_type_code, title, retention_class, status, current_version_no)
                values (?, ?, 'core', 'core.legal_entity', ?, ?, 'EVIDENCE', 'Hợp đồng dịch vụ', 'COMPANY_RECORDS',
                        'ACTIVE', 1)""", tenant, id, le, le);
        ADMIN.update("""
                insert into core.document_version (tenant_id, document_id, version_no, object_key, file_name, content_type,
                       size_bytes, sha256, scan_status) values (?, ?, 1, ?, 'hop-dong.pdf', ?, 9, repeat('a', 64), 'CLEAN')""",
                tenant, id, key, mediaType);
        new TestObjectStorage().put(tenant, key, mediaType, "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), false);
        return id;
    }

    @Test
    void sendsSignsAndStoresTheSignedVersion() throws Exception {
        UUID tenant = FIX.tenant("esign");
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        UUID doc = pdfDocument(tenant, le, "application/pdf");
        UUID role = FIX.role(tenant, "LE_VIEW", false, "core.legal_entity.view");
        TestUser viewer = FIX.user(tenant, "viewer@test.local");
        FIX.assign(viewer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // validation, access
        mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"signers\":[]}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-signers"));
        mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(viewer))
                        .contentType(MediaType.APPLICATION_JSON).content(SIGNERS))
                .andExpect(status().isForbidden());
        TestESignatureProvider.failNextSend = true;
        mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(SIGNERS))
                .andExpect(status().isBadGateway());

        String body = mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(SIGNERS))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.signers.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");
        String ref = ADMIN.queryForObject("select provider_ref from core.esign_request where id = ?::uuid", String.class, id);
        assertThat(new String(TestESignatureProvider.sentContent(ref), StandardCharsets.US_ASCII)).startsWith("%PDF");
        mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(SIGNERS))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("esign-in-progress"));

        // still pending
        mvc.perform(post("/api/v1/core/esign-requests/" + id + "/refresh").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));

        // signed at the provider: the polling task stores the signed PDF as version 2
        TestESignatureProvider.sign(ref);
        assertThat(esign.pollAll()).isGreaterThanOrEqualTo(1);
        mvc.perform(get("/api/v1/core/esign-requests/" + id).with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SIGNED"))
                .andExpect(jsonPath("$.signedVersionNo").value(2))
                .andExpect(jsonPath("$.evidence.certificates[0].issuer").value("CN=Test CA"))
                .andExpect(jsonPath("$.signers[0].status").value("SIGNED"));
        assertThat(ADMIN.queryForObject("""
                select source || ':' || version_no from core.document_version
                 where tenant_id = ? and document_id = ? order by version_no desc limit 1""", String.class, tenant, doc))
                .isEqualTo("SIGNED:2");
        assertThat(ADMIN.queryForObject("select current_version_no from core.document where id = ?", Integer.class, doc))
                .isEqualTo(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'core.ESignFinished'
                   and recipient_user_id = ?""", Integer.class, tenant, owner.userId())).isEqualTo(1);
        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and object_type = 'document' and object_id = ?
                   and action like 'ESIGN%' order by occurred_at, id""", String.class, tenant, doc))
                .containsExactly("ESIGN_SEND", "ESIGN_SIGNED");

        // a second request is declined; a third is cancelled
        String second = JsonPath.read(mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content(SIGNERS)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
        TestESignatureProvider.decline(ADMIN.queryForObject("select provider_ref from core.esign_request where id = ?::uuid",
                String.class, second), "Sai thông tin");
        mvc.perform(post("/api/v1/core/esign-requests/" + second + "/refresh").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.failureReason").value("Sai thông tin"));
        String third = JsonPath.read(mvc.perform(post("/api/v1/core/documents/" + doc + "/esign").with(as(owner))
                .contentType(MediaType.APPLICATION_JSON).content(SIGNERS)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(post("/api/v1/core/esign-requests/" + third + "/cancel").with(as(viewer)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/core/esign-requests/" + third + "/cancel").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(TestESignatureProvider.cancelled(ADMIN.queryForObject(
                "select provider_ref from core.esign_request where id = ?::uuid", String.class, third))).isTrue();
        mvc.perform(get("/api/v1/core/documents/" + doc + "/esign-requests").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));

        // only PDFs
        UUID word = pdfDocument(tenant, le, "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        mvc.perform(post("/api/v1/core/documents/" + word + "/esign").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(SIGNERS))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("esign-pdf-only"));
    }
}
