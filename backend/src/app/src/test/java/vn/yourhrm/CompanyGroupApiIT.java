package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.core.api.CompanyGroupProvisioning;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Company group profile (BR-CORE-001, US-CORE-001): idempotent provisioning, edit, audit, permissions. */
class CompanyGroupApiIT extends IntegrationTest {

    @Autowired
    CompanyGroupProvisioning provisioning;

    @Autowired
    DocumentScanResults scans;

    private boolean provision(UUID tenant) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, null, "provision", null), provisioning::provision);
    }

    @Test
    void provisioningCreatesTheProfileOnceFromTheTenantDefaults() throws Exception {
        UUID tenant = FIX.tenant("cg-prov");
        TestUser owner = FIX.owner(tenant);
        mvc.perform(get("/api/v1/core/company-group").with(as(owner)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("company-group-not-provisioned"));

        assertThat(provision(tenant)).isTrue();
        assertThat(provision(tenant)).isFalse(); // event redelivery: no-op
        assertThat(ADMIN.queryForObject("select count(*) from core.company_group where tenant_id = ?", Integer.class,
                tenant)).isEqualTo(1);

        String tenantName = ADMIN.queryForObject("select name from saas.tenant where id = ?", String.class, tenant);
        mvc.perform(get("/api/v1/core/company-group").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(tenantName))
                .andExpect(jsonPath("$.defaultLocale").value("vi-VN"))
                .andExpect(jsonPath("$.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.currencyCode").value("VND"))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void ownerEditsTheProfileWithOptimisticLockingAndEveryChangeIsAudited() throws Exception {
        UUID tenant = FIX.tenant("cg-edit");
        TestUser owner = FIX.owner(tenant);
        provision(tenant);

        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Tập đoàn ABC","defaultLocale":"en-US","timeZone":"Asia/Ho_Chi_Minh",
                                 "currencyCode":"VND","version":0}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Tập đoàn ABC"))
                .andExpect(jsonPath("$.defaultLocale").value("en-US"))
                .andExpect(jsonPath("$.updatedBy").value(owner.userId().toString()))
                .andExpect(jsonPath("$.version").value(1));

        // a stale version is rejected
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"X","defaultLocale":"vi-VN","timeZone":"Asia/Ho_Chi_Minh",
                                 "currencyCode":"VND","version":0}"""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("stale-version"));

        Integer audited = ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_type = 'company_group' and action = 'UPDATE' and actor_id = ?""",
                Integer.class, tenant, owner.userId());
        assertThat(audited).isEqualTo(1);
    }

    @Test
    void invalidDefaultsAndUnknownLogoAreRejected() throws Exception {
        UUID tenant = FIX.tenant("cg-bad");
        TestUser owner = FIX.owner(tenant);
        provision(tenant);
        String body = """
                {"name":"G","defaultLocale":"%s","timeZone":"%s","currencyCode":"%s","logoDocumentId":%s,"version":0}""";
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("vietnamese", "Asia/Ho_Chi_Minh", "VND", "null")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-locale"));
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("vi-VN", "Mars/Olympus", "VND", "null")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-time-zone"));
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("vi-VN", "Asia/Ho_Chi_Minh", "QQQ", "null")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-currency"));
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(body.formatted("vi-VN", "Asia/Ho_Chi_Minh", "VND", "\"" + UUID.randomUUID() + "\"")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-document"));
    }

    @Test
    void theLogoIsACompanyLogoDocumentOfTheProfileUploadedByWhoMayEditIt() throws Exception {
        UUID tenant = FIX.tenant("cg-logo");
        TestUser owner = FIX.owner(tenant);
        provision(tenant);
        UUID le = FIX.legalEntity(tenant, "LE-LOGO");
        String groupId = JsonPath.read(mvc.perform(get("/api/v1/core/company-group").with(as(owner)))
                .andReturn().getResponse().getContentAsString(), "$.id");

        // a PNG for the profile: accepted, and usable as the logo while its scan is still pending
        String logo = JsonPath.read(uploadLogo(owner, groupId, "logo.png", "image/png", DocumentIT.PNG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ownerEntityType").value("core.company_group"))
                .andExpect(jsonPath("$.confidentiality").value("PUBLIC"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(PROFILE.formatted("\"" + logo + "\"", 0)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.logoDocumentId").value(logo));

        // only images; and not for a record that is not this tenant's profile
        uploadLogo(owner, groupId, "logo.pdf", "application/pdf", DocumentIT.PDF)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("media-type-not-allowed"));
        uploadLogo(owner, UUID.randomUUID().toString(), "logo.png", "image/png", DocumentIT.PNG)
                .andExpect(status().isForbidden());

        // a logo uploaded below PUBLIC could not be shown to everyone, so it is refused
        String internal = JsonPath.read(mvc.perform(multipart("/api/v1/core/documents")
                        .file(new MockMultipartFile("file", "logo.png", "image/png", DocumentIT.PNG))
                        .param("documentTypeCode", "COMPANY_LOGO").param("ownerEntityId", groupId)
                        .param("confidentiality", "INTERNAL").with(as(owner)))
                .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(PROFILE.formatted("\"" + internal + "\"", 1)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-logo-document"));

        // a document of another type is not a logo
        String evidence = JsonPath.read(DocumentIT.upload(mvc, owner, "EVIDENCE", le, le, "x.png", "image/png",
                DocumentIT.PNG).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(PROFILE.formatted("\"" + evidence + "\"", 1)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-logo-document"));

        // uploading needs the right to edit the profile, which is tenant-wide
        UUID role = FIX.role(tenant, "CG_LE_ADMIN", false, "core.company_group.view", "core.company_group.update");
        TestUser leAdmin = FIX.user(tenant, "le-logo@test.local");
        FIX.assign(leAdmin, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        uploadLogo(leAdmin, groupId, "logo.png", "image/png", DocumentIT.PNG).andExpect(status().isForbidden());
    }


    @Test
    void everyUserOfTheTenantSeesTheCleanLogoAndNoOtherTenantDoes() throws Exception {
        UUID tenant = FIX.tenant("cg-logo-pub");
        TestUser owner = FIX.owner(tenant);
        provision(tenant);
        UUID le = FIX.legalEntity(tenant, "LE-PUB");
        String groupId = JsonPath.read(mvc.perform(get("/api/v1/core/company-group").with(as(owner)))
                .andReturn().getResponse().getContentAsString(), "$.id");
        TestUser nobody = FIX.user(tenant, "plain@test.local"); // no role at all
        UUID role = FIX.role(tenant, "LE_ONLY", false, "core.legal_entity.view");
        TestUser leUser = FIX.user(tenant, "le-only@test.local");
        FIX.assign(leUser, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);

        mvc.perform(get("/api/v1/core/company-group/logo").with(as(nobody)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentId").doesNotExist())
                .andExpect(jsonPath("$.url").doesNotExist());

        String logo = JsonPath.read(uploadLogo(owner, groupId, "logo.png", "image/png", DocumentIT.PNG)
                .andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(put("/api/v1/core/company-group").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content(PROFILE.formatted("\"" + logo + "\"", 0)))
                .andExpect(status().isOk());

        // set but still being scanned: known, not served
        mvc.perform(get("/api/v1/core/company-group/logo").with(as(nobody)))
                .andExpect(jsonPath("$.documentId").value(logo)).andExpect(jsonPath("$.status").value("PENDING_SCAN"))
                .andExpect(jsonPath("$.url").doesNotExist());

        DocumentIT.scanned(scans, tenant, UUID.fromString(logo), 1, "CLEAN");
        for (TestUser u : List.of(nobody, leUser, owner)) {
            mvc.perform(get("/api/v1/core/company-group/logo").with(as(u)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.documentId").value(logo))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("https://storage.test/" + tenant)))
                    .andExpect(jsonPath("$.expiresAt").isString());
        }
        // the document API itself still follows the profile's permission
        mvc.perform(post("/api/v1/core/documents/" + logo + "/download-link").with(as(nobody)))
                .andExpect(status().isForbidden());

        // another tenant sees only its own (here: none)
        UUID other = FIX.tenant("cg-logo-other");
        TestUser otherOwner = FIX.owner(other);
        provision(other);
        mvc.perform(get("/api/v1/core/company-group/logo").with(as(otherOwner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentId").doesNotExist());
    }

    private static final String PROFILE = """
            {"name":"G","defaultLocale":"vi-VN","timeZone":"Asia/Ho_Chi_Minh","currencyCode":"VND",
             "logoDocumentId":%s,"version":%d}""";

    private org.springframework.test.web.servlet.ResultActions uploadLogo(TestUser user, String owner, String name,
            String media, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/v1/core/documents").file(new MockMultipartFile("file", name, media, content))
                .param("documentTypeCode", "COMPANY_LOGO").param("ownerEntityId", owner).with(as(user)));
    }

    @Test
    void viewNeedsAnyScopeButEditNeedsATenantWideGrant() throws Exception {
        UUID tenant = FIX.tenant("cg-perm");
        provision(tenant);
        UUID le = FIX.legalEntity(tenant, "LE-CG");
        UUID role = FIX.role(tenant, "CG_LE_ADMIN", false, "core.company_group.view", "core.company_group.update");
        TestUser leAdmin = FIX.user(tenant, "le-admin@test.local");
        FIX.assign(leAdmin, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        TestUser nobody = FIX.user(tenant, "nobody@test.local");

        mvc.perform(get("/api/v1/core/company-group").with(as(leAdmin))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/core/company-group").with(as(nobody))).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/core/company-group").with(as(leAdmin)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"G","defaultLocale":"vi-VN","timeZone":"Asia/Ho_Chi_Minh",
                                 "currencyCode":"VND","version":0}"""))
                .andExpect(status().isForbidden());
    }
}
