package vn.yourhrm.saas;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;

/**
 * Shared fixtures of the Phase-2 billing tests (BR-SAAS-004..020): a plan version, a tenant provisioned through the
 * back-office wizard (so it has its billing party, subscription, items and owner), and JSON helpers.
 */
abstract class BillingTestBase extends IntegrationTest {

    protected final UUID sales = Ids.newId();

    protected RequestPostProcessor op() {
        return asOperator(sales, COMMERCIAL_ADMIN);
    }

    protected static String sfx() {
        return Ids.newId().toString().substring(26);
    }

    /** A published plan version with core/hr/att/pay, on sale from 2025-01-01. */
    protected UUID planVersion(String sfx) {
        if (count("select count(*) from saas.legal_param_pack where status = 'PUBLISHED'") == 0) {
            ADMIN.update("""
                    insert into saas.legal_param_pack (pack_code, pack_version, title, status, published_at, content_sha256)
                    values ('IT-TENANT', 1, 'IT tenant pack', 'PUBLISHED', now(), 'it')
                    on conflict do nothing""");
        }
        ADMIN.update("""
                insert into saas.baseline_capability (feature_key, owner_module, description, valid_from)
                values ('baseline.people.master', 'hr', 'People master data', date '2020-01-01'),
                       ('baseline.att.excel_import', 'att', 'Attendance Excel import', date '2020-01-01')
                on conflict do nothing""");
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói', 'Plan')", plan,
                "BIL-" + sfx);
        UUID pv = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, limits, valid_from)
                values (?, ?, 1, '["core","hr","att","pay"]', '{"legal_entities":3}', date '2025-01-01')""", pv, plan);
        return pv;
    }

    /** Provisions a tenant on {@code pv} (modules core, hr, pay; 50 committed seats) and returns its id. */
    protected UUID tenant(String sfx, UUID pv) throws Exception {
        return tenant(sfx, pv, "2026-01-01", false);
    }

    protected UUID tenant(String sfx, UUID pv, String startDate, boolean trial) throws Exception {
        String slug = "bil-" + sfx;
        String body = mvc.perform(post("/api/v1/platform/tenants").with(op()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slug":"%s","name":"Công ty %s","trial":%s,
                                 "billingParty":{"buyerTaxCode":"0301234567","buyerName":"Công ty %s","buyerAddress":"Q1, HCM",
                                                 "einvoiceEmail":"ketoan@%s.vn"},
                                 "legalEntity":{"code":"LE%s","legalNameVi":"Công ty TNHH %s","taxCode":"0301234567"},
                                 "subscription":{"planVersionId":"%s","startDate":"%s","committedSeats":50,
                                                 "modules":[{"code":"core"},{"code":"hr"},{"code":"pay","priceOverride":30000}]},
                                 "owner":{"email":"owner@%s.vn","fullName":"Nguyễn Văn A"}}"""
                                .formatted(slug, slug, trial, slug, slug, sfx, slug, pv, startDate, slug)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.tenantId"));
    }

    /** The provisioned tenant's owner (TENANT_OWNER role, every permission). */
    protected vn.yourhrm.support.TestFixtures.TestUser owner(UUID tenant) {
        UUID identity = ADMIN.queryForObject("select owner_identity_id from saas.tenant where id = ?", UUID.class,
                tenant);
        UUID user = ADMIN.queryForObject("select id from core.user_account where tenant_id = ? and identity_id = ?",
                UUID.class, tenant, identity);
        return new vn.yourhrm.support.TestFixtures.TestUser(tenant, user, identity, "owner");
    }

    protected ResultActions asGet(vn.yourhrm.support.TestFixtures.TestUser u, String path) throws Exception {
        return mvc.perform(get(path).with(as(u)));
    }

    protected ResultActions asPost(vn.yourhrm.support.TestFixtures.TestUser u, String path, String json)
            throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON)
                .content(json == null ? "{}" : json));
    }

    protected ResultActions opGet(String path) throws Exception {
        return mvc.perform(get(path).with(op()));
    }

    protected ResultActions opPost(String path, String json) throws Exception {
        return mvc.perform(post(path).with(op()).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    protected ResultActions opPut(String path, String json) throws Exception {
        return mvc.perform(put(path).with(op()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    protected ResultActions opDelete(String path) throws Exception {
        return mvc.perform(delete(path).with(op()));
    }

    protected static String read(ResultActions r, String path) throws Exception {
        Object v = JsonPath.read(r.andReturn().getResponse().getContentAsString(), path);
        return v == null ? null : v.toString();
    }

    protected static long count(String sql, Object... args) {
        Long n = ADMIN.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
