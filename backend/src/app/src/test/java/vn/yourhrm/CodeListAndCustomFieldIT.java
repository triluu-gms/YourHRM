package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Tenant code lists on top of vendor lists (BR-CORE-083) and custom fields (BR-CORE-086). */
class CodeListAndCustomFieldIT extends IntegrationTest {

    static UUID tenant;
    static TestUser owner;
    static UUID le;

    @BeforeAll
    static void data() {
        tenant = FIX.tenant("cfield");
        owner = FIX.owner(tenant);
        le = FIX.legalEntity(tenant, "LE-CF");
        ADMIN.update("""
                insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, is_statutory, owner_module)
                values ('DEV3_EXT', 'Danh mục mở', 'Extensible', true, false, 'core'),
                       ('DEV3_STAT', 'Danh mục luật định', 'Statutory', false, true, 'core')
                on conflict do nothing""");
        ADMIN.update("""
                insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                values (sys.global_tenant_id(), 'DEV3_EXT', 'A', 'Loại A', 'Type A'),
                       (sys.global_tenant_id(), 'DEV3_STAT', 'X', 'Loại X', 'Type X')
                on conflict do nothing""");
    }

    private ResultActions send(TestUser u, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
            String body) throws Exception {
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ================================================================================================ code lists

    @Test
    void tenantListsAndValuesExtendTheVendorLists() throws Exception {
        String admin = "/api/v1/core/code-list-admin";
        send(owner, post(admin), "{\"listCode\":\"SHIRT\",\"nameVi\":\"Áo\",\"nameEn\":\"Shirt\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-list-code"));
        send(owner, post(admin), "{\"listCode\":\"T_SHIRT_SIZE\",\"nameVi\":\"Cỡ áo\",\"nameEn\":\"Shirt size\"}")
                .andExpect(status().isCreated());
        send(owner, post(admin), "{\"listCode\":\"T_SHIRT_SIZE\",\"nameVi\":\"Cỡ áo\",\"nameEn\":\"Shirt size\"}")
                .andExpect(status().isConflict());
        send(owner, post(admin + "/T_SHIRT_SIZE/values"), "{\"valueCode\":\"M\",\"labelVi\":\"Vừa\",\"labelEn\":\"Medium\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.origin").value("TENANT"));

        // vendor list, tenant-extensible: own value yes, vendor code no; a vendor value can be switched off
        send(owner, post(admin + "/DEV3_EXT/values"), "{\"valueCode\":\"B\",\"labelVi\":\"Loại B\",\"labelEn\":\"Type B\"}")
                .andExpect(status().isCreated());
        send(owner, post(admin + "/DEV3_EXT/values"), "{\"valueCode\":\"A\",\"labelVi\":\"A\",\"labelEn\":\"A\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("vendor-value"));
        send(owner, post(admin + "/DEV3_STAT/values"), "{\"valueCode\":\"Y\",\"labelVi\":\"Y\",\"labelEn\":\"Y\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("statutory-list"));
        mvc.perform(post(admin + "/DEV3_EXT/values/A/deactivate").with(as(owner))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/core/master-data/code-lists/DEV3_EXT/values").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].valueCode", hasItem("B")))
                .andExpect(jsonPath("$[*].valueCode", not(hasItem("A"))));
        mvc.perform(delete(admin + "/DEV3_EXT/values/A/override").with(as(owner))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/core/master-data/code-lists/DEV3_EXT/values").with(as(owner)))
                .andExpect(jsonPath("$[*].valueCode", hasItem("A")));

        // the tenant list is visible through master data, and only to this tenant
        mvc.perform(get("/api/v1/core/master-data/code-lists").with(as(owner)))
                .andExpect(jsonPath("$[*].listCode", hasItem("T_SHIRT_SIZE")));
        mvc.perform(get("/api/v1/core/master-data/code-lists/T_SHIRT_SIZE/values").with(as(owner)))
                .andExpect(jsonPath("$[*].valueCode", hasItem("M")));
        UUID other = FIX.tenant("cfield-other");
        TestUser otherOwner = FIX.owner(other);
        mvc.perform(get("/api/v1/core/master-data/code-lists").with(as(otherOwner)))
                .andExpect(jsonPath("$[*].listCode", not(hasItem("T_SHIRT_SIZE"))));
        // a value cannot point at another tenant's list (trigger)
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update("""
                insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                values (?, 'T_SHIRT_SIZE', 'L', 'L', 'L')""", other)).hasMessageContaining("T_SHIRT_SIZE");
    }

    // ================================================================================================ custom fields

    @Test
    void customFieldsAreValidatedMaskedAndEncrypted() throws Exception {
        send(owner, post("/api/v1/core/code-list-admin"), "{\"listCode\":\"T_SITE_ZONE\",\"nameVi\":\"Khu\",\"nameEn\":\"Zone\"}")
                .andExpect(status().isCreated());
        send(owner, post("/api/v1/core/code-list-admin/T_SITE_ZONE/values"),
                "{\"valueCode\":\"N\",\"labelVi\":\"Bắc\",\"labelEn\":\"North\"}").andExpect(status().isCreated());

        String defs = "/api/v1/core/custom-fields";
        mvc.perform(get(defs + "/targets").with(as(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].table", hasItem("org_unit")));
        send(owner, post(defs), field("bad_type", "MONEY", null, "P1", null, null))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-data-type"));
        send(owner, post(defs), field("zone", "CODE", "T_NOPE", "P1", null, null))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-code-list"));
        send(owner, post(defs), field("secret_ref", "TEXT", null, "P3", null, null))
                .andExpect(status().isUnprocessableContent());

        send(owner, post(defs), field("badge", "TEXT", null, "P1", null, "{\"regex\":\"[A-Z]{3}\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("badge"));
        send(owner, post(defs), field("zone", "CODE", "T_SITE_ZONE", "P1", null, null)).andExpect(status().isCreated());
        send(owner, post(defs), field("secret_ref", "TEXT", null, "P3", "core.custom_field.manage", null)
                        .replace("\"maskStyle\":null", "\"maskStyle\":\"LAST4\""))
                .andExpect(status().isCreated());

        OrgUnit unit = FIX.orgUnit(tenant, "CF-" + UUID.randomUUID().toString().substring(0, 8), null, le, null,
                TestFixtures.EPOCH, null);
        String values = "/api/v1/core/custom-field-values/core/org_unit/" + unit.id();
        send(owner, put(values), "{\"badge\":\"abc\",\"zone\":\"Q\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-custom-field-values"));
        send(owner, put(values), "{\"badge\":\"ABC\",\"zone\":\"N\",\"secret_ref\":\"REF-123456\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.values.badge.value").value("ABC"))
                .andExpect(jsonPath("$.values.secret_ref.value").value("REF-123456"));
        // P3 is stored encrypted only
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.custom_field_value v join core.custom_field_def d
                    on d.tenant_id = v.tenant_id and d.id = v.custom_field_def_id
                 where v.target_id = ? and d.field_code = 'secret_ref' and v.value_text is null and v.value_enc is not null""",
                Integer.class, unit.id())).isOne();

        // a viewer sees the record's fields but the P3 value masked; without the record permission nothing
        UUID viewerRole = FIX.role(tenant, "OU_VIEWER_" + UUID.randomUUID().toString().substring(0, 4).toUpperCase(),
                false, "core.org_unit.view");
        TestUser viewer = FIX.user(tenant, "cfv-" + UUID.randomUUID() + "@test.local");
        FIX.assign(viewer, viewerRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(get(values).with(as(viewer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.values.badge.value").value("ABC"))
                .andExpect(jsonPath("$.values.secret_ref.masked").value(true))
                .andExpect(jsonPath("$.values.secret_ref.value", nullValue()));
        send(viewer, put(values), "{\"badge\":\"XYZ\"}").andExpect(status().isForbidden());
        TestUser stranger = FIX.user(tenant, "cfs-" + UUID.randomUUID() + "@test.local");
        mvc.perform(get(values).with(as(stranger))).andExpect(status().isForbidden());
    }

    private static String field(String code, String type, String list, String pii, String viewPermission,
            String validation) {
        return """
                {"targetSchema":"core","targetTable":"org_unit","code":"%s","labelVi":"Trường %s","labelEn":"Field %s",
                 "dataType":"%s","codeListCode":%s,"piiClass":"%s","viewPermission":%s,"maskStyle":null,
                 "validation":%s}"""
                .formatted(code, code, code, type, list == null ? "null" : "\"" + list + "\"", pii,
                        viewPermission == null ? "null" : "\"" + viewPermission + "\"",
                        validation == null ? "null" : validation);
    }
}
