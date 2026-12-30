package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * No-code form customisation (BR-SAAS-028): draft, publish, every user applies the published layout, revert to an
 * older version as a new version, back to the default; the layout's shape is checked; tenants are isolated.
 */
class FormLayoutIT extends IntegrationTest {

    private static final String BASE = "/api/v1/saas/form-layouts";
    private static final String FORM = BASE + "/people.family_member";

    @Test
    void draftPublishRevertAndReset() throws Exception {
        UUID tenant = FIX.tenant("frm");
        TestUser admin = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "R_FRM", false, SaasPermissions.FORM_LAYOUT_VIEW,
                SaasPermissions.FORM_LAYOUT_UPDATE);
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser clerk = FIX.user(tenant, "clerk@frm.local");

        // nothing customised: the module's default (empty layout), for anyone
        mvc.perform(get(FORM + "/effective").with(as(clerk)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").doesNotExist())
                .andExpect(jsonPath("$.layout.fields").doesNotExist());
        mvc.perform(put(FORM + "/draft").with(as(clerk)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"layout\":{}}"))
                .andExpect(status().isForbidden());

        // shape checks
        mvc.perform(put(BASE + "/People/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"layout\":{}}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-form-key"));
        for (String bad : List.of("{\"fields\":[{\"key\":\"a\"},{\"key\":\"a\"}]}",
                "{\"fields\":[{\"key\":\"a\",\"section\":\"x\"}]}",
                "{\"fields\":[{\"key\":\"a\",\"labelVi\":\"<script>\"}]}",
                "{\"fields\":[{\"key\":\"a\",\"required\":false}]}",
                "{\"fields\":[{\"key\":\"a\",\"hidden\":\"yes\"}]}",
                "{\"script\":1}")) {
            mvc.perform(put(FORM + "/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"layout\":" + bad + "}"))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("invalid-form-layout"));
        }

        // v1: draft (saved twice, still v1), not applied until published
        String v1 = """
                {"layout":{"sections":[{"key":"tax","labelVi":"Thuế","labelEn":"Tax"}],
                 "fields":[{"key":"taxCode","section":"tax","labelVi":" MST người phụ thuộc "},
                           {"key":"relationshipCode"},{"key":"nationalId","hidden":true},{"key":"birthDate","hidden":false}]},
                 "note":"MST first"}""";
        mvc.perform(put(FORM + "/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk());
        mvc.perform(put(FORM + "/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.draft.version").value(1))
                .andExpect(jsonPath("$.draft.layout.fields[0].labelVi").value("MST người phụ thuộc"))
                .andExpect(jsonPath("$.draft.layout.fields[3].hidden").doesNotExist())
                .andExpect(jsonPath("$.published").doesNotExist());
        mvc.perform(get(FORM + "/effective").with(as(clerk))).andExpect(jsonPath("$.version").doesNotExist());
        mvc.perform(post(FORM + "/draft/publish").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published.version").value(1))
                .andExpect(jsonPath("$.draft").doesNotExist());
        mvc.perform(post(FORM + "/draft/publish").with(as(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("form-layout-no-draft"));
        mvc.perform(get(FORM + "/effective").with(as(clerk)))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.layout.fields[0].key").value("taxCode"))
                .andExpect(jsonPath("$.layout.fields[2].hidden").value(true));

        // v2 published, then revert to v1 -> v3 (a copy), v2 superseded
        mvc.perform(put(FORM + "/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"layout\":{\"fields\":[{\"key\":\"birthDate\",\"labelEn\":\"Born\"}]}}"))
                .andExpect(jsonPath("$.draft.version").value(2));
        mvc.perform(post(FORM + "/draft/publish").with(as(admin))).andExpect(jsonPath("$.published.version").value(2));
        mvc.perform(post(FORM + "/versions/2/revert").with(as(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("form-layout-already-current"));
        mvc.perform(post(FORM + "/versions/1/revert").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"v2 confused HR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published.version").value(3))
                .andExpect(jsonPath("$.published.revertedFrom").value(1))
                .andExpect(jsonPath("$.published.layout.fields[0].key").value("taxCode"))
                .andExpect(jsonPath("$.versions.length()").value(3))
                .andExpect(jsonPath("$.versions[1].status").value("SUPERSEDED"));

        // a draft open during a revert is published after it, with the next number
        mvc.perform(put(FORM + "/draft").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"layout\":{\"fields\":[{\"key\":\"deceased\",\"hidden\":true}]}}"))
                .andExpect(jsonPath("$.draft.version").value(4));
        mvc.perform(post(FORM + "/versions/2/revert").with(as(admin)))
                .andExpect(jsonPath("$.published.version").value(5))
                .andExpect(jsonPath("$.draft.version").value(4));
        mvc.perform(post(FORM + "/draft/publish").with(as(admin)))
                .andExpect(jsonPath("$.published.version").value(6))
                .andExpect(jsonPath("$.published.layout.fields[0].key").value("deceased"));

        // back to the default form
        mvc.perform(post(FORM + "/reset").with(as(admin)))
                .andExpect(jsonPath("$.published.version").value(7))
                .andExpect(jsonPath("$.published.layout.fields").doesNotExist());
        mvc.perform(get(FORM + "/effective").with(as(clerk))).andExpect(jsonPath("$.layout.fields").doesNotExist());
        mvc.perform(get(BASE).with(as(admin)))
                .andExpect(jsonPath("$[0].formKey").value("people.family_member"))
                .andExpect(jsonPath("$[0].published").value(7))
                .andExpect(jsonPath("$[0].versions").value(6));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'FORM_LAYOUT_PUBLISHED'""",
                Integer.class, tenant)).isEqualTo(6);

        // another tenant sees only its own default
        UUID other = FIX.tenant("frm2");
        TestUser otherUser = FIX.owner(other);
        mvc.perform(get(FORM + "/effective").with(as(otherUser))).andExpect(jsonPath("$.version").doesNotExist());
        mvc.perform(delete(FORM + "/draft").with(as(admin))).andExpect(status().isOk());
    }
}
