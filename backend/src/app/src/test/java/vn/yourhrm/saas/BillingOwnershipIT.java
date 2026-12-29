package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-020: the Tenant Owner transfers the ownership to an active user, who accepts (both with step-up); or, the
 * owner unreachable, the vendor verifies the documents of legal authority and another operator approves.
 */
class BillingOwnershipIT extends BillingTestBase {

    static final String OWN = "/api/v1/saas/ownership-transfers";

    static RequestPostProcessor stepUp(TestUser u) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.subject(u.identityId().toString()).claim("tenant_id", u.tenantId().toString())
                        .claim("acr", "step-up").claim("auth_time", Instant.now().getEpochSecond()));
    }

    ResultActions postAs(RequestPostProcessor who, String path, String json) throws Exception {
        return mvc.perform(post(path).with(who).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    boolean ownerRole(UUID tenant, UUID user) {
        return count("""
                select count(*) from core.role_assignment a join core.role r on r.tenant_id = a.tenant_id and r.id = a.role_id
                 where a.tenant_id = ? and a.user_id = ? and r.code = 'TENANT_OWNER'
                   and a.valid_from <= ? and (a.valid_to is null or a.valid_to > ?)""",
                tenant, user, today(), today()) > 0;
    }

    @Test
    void theOwnerTransfersToAnActiveUserWhoAccepts() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        TestUser owner = owner(tenant);
        TestUser next = FIX.user(tenant, "ke-nhiem-" + sfx);
        String body = "{\"toUserAccountId\":\"" + next.userId() + "\",\"reason\":\"Bàn giao giám đốc mới\"}";

        // step-up is required; the target must be another active user
        asPost(owner, OWN, body).andExpect(status().isForbidden());
        postAs(stepUp(owner), OWN, "{\"toUserAccountId\":\"" + owner.userId() + "\",\"reason\":\"x\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("same-owner"));
        // someone who is not the owner cannot start one
        postAs(stepUp(next), OWN, body).andExpect(status().isForbidden());

        String id = read(postAs(stepUp(owner), OWN, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_ACCEPTANCE")), "$.id");
        postAs(stepUp(owner), OWN, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("transfer-open"));
        asGet(next, OWN).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
        // only the addressee accepts
        postAs(stepUp(owner), OWN + "/" + id + "/accept", null).andExpect(status().isConflict());
        postAs(stepUp(next), OWN + "/" + id + "/accept", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        assertThat(ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class, tenant))
                .isEqualTo(next.identityId());
        assertThat(ownerRole(tenant, next.userId())).isTrue();
        assertThat(ownerRole(tenant, owner.userId())).isFalse();
        assertThat(selfServiceAudits("OWNERSHIP_TRANSFERRED", tenant, next.userId())).isEqualTo(1);
    }

    @Test
    void aVendorVerifiedTransferNeedsAnotherOperator() throws Exception {
        String sfx = sfx();
        UUID tenant = tenant(sfx, planVersion(sfx));
        TestUser owner = owner(tenant);
        TestUser next = FIX.user(tenant, "phap-ly-" + sfx);
        String base = "/api/v1/platform/billing/tenants/" + tenant + "/ownership-transfers";

        opPost(base, "{\"toUserAccountId\":\"" + next.userId() + "\",\"reason\":\"Chủ cũ nghỉ việc\"}")
                .andExpect(status().isUnprocessableEntity());
        String id = read(opPost(base, """
                {"toUserAccountId":"%s","reason":"Chủ cũ nghỉ việc, không liên lạc được",
                 "evidenceRef":"Quyết định bổ nhiệm 12/QĐ-HĐQT + GPKD (ticket SUP-%s)"}""".formatted(next.userId(), sfx))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL")), "$.id");
        // the requester cannot approve their own request
        opPost(base + "/" + id + "/approve", null).andExpect(status().isForbidden());
        postAs(asOperator(Ids.newId(), COMMERCIAL_ADMIN), base + "/" + id + "/approve", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(ownerRole(tenant, next.userId())).isTrue();
        assertThat(ownerRole(tenant, owner.userId())).isFalse();
        assertThat(count("select count(*) from saas.billing_notice where tenant_id = ? and kind = 'OWNERSHIP_TRANSFER_NOTICE'",
                tenant)).isEqualTo(1);
    }
}
