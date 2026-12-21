package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dedicated tier and tier moves (BR-SAAS-022): a real move needs a rehearsal; plan outside the payroll window; freeze
 * makes the tenant read-only; row counts must match; the switch moves the placement and the tier and reopens writes;
 * a frozen move rolls back; a dedicated cluster holds one tenant.
 */
class TierMoveIT extends IntegrationTest {

    private static final UUID OPS = UUID.randomUUID();
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @Autowired
    JsonMapper json;

    record Tenant(UUID id, TestUser admin) {
    }

    Tenant tenant(String prefix, String cluster) {
        UUID id = FIX.tenant(prefix);
        ADMIN.update("insert into saas.tenant_placement (tenant_id, cluster_id, tier, state) values (?, ?, 'SHARED', 'ACTIVE')",
                id, cluster);
        TestUser admin = FIX.owner(id);
        UUID role = FIX.role(id, "R_TM", false, SaasPermissions.WHITE_LABEL_VIEW, SaasPermissions.WHITE_LABEL_UPDATE);
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new Tenant(id, admin);
    }

    ResultActions op(String method, String path, String body) throws Exception {
        var req = switch (method) {
            case "PUT" -> put(path);
            case "GET" -> get(path);
            default -> post(path);
        };
        req = req.with(asOperator(OPS, "PLATFORM_OPS"));
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    String id(ResultActions r) throws Exception {
        assertThat(r.andReturn().getResponse().getStatus())
                .as(r.andReturn().getResponse().getContentAsString()).isEqualTo(201);
        return json.readTree(r.andReturn().getResponse().getContentAsString()).path("id").asString();
    }

    /** The 10th of next month, 09:00 VN: inside the allowed window. */
    static Instant allowedStart() {
        return LocalDate.now(VN).plusMonths(1).withDayOfMonth(10).atTime(9, 0).atZone(VN).toInstant();
    }

    String counts(UUID tenant) {
        return ADMIN.queryForObject("select jsonb_object_agg(table_name, row_count)::text from saas.tenant_row_counts(?)", String.class, tenant);
    }

    String verifyBody(UUID tenant, Instant start, long minutes) {
        String c = counts(tenant);
        return "{\"copyStartedAt\":\"" + start + "\",\"copyFinishedAt\":\"" + start.plus(minutes, ChronoUnit.MINUTES)
                + "\",\"sourceCounts\":" + c + ",\"targetCounts\":" + c + "}";
    }

    @Test
    void rehearseThenMoveToADedicatedCluster() throws Exception {
        String sfx = UUID.randomUUID().toString().substring(0, 8);
        String ded = "ded-" + sfx;
        Tenant t = tenant("tm", "pool-hcm-01");

        op("POST", "/api/v1/platform/ops/clusters", "{\"id\":\"" + ded + "\",\"kind\":\"DEDICATED\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("DEDICATED"))
                .andExpect(jsonPath("$.tenants").value(0));
        op("POST", "/api/v1/platform/ops/clusters", "{\"id\":\"" + ded + "\",\"kind\":\"DEDICATED\"}")
                .andExpect(status().isConflict());
        op("GET", "/api/v1/platform/ops/clusters", null)
                .andExpect(jsonPath("$[?(@.id == 'pool-hcm-01')].kind").value("POOL"));

        String plan = "{\"toCluster\":\"" + ded + "\",\"plannedStart\":\"" + allowedStart()
                + "\",\"reason\":\"Enterprise contract\"}";
        // not rehearsed yet; payroll window refused
        op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves", plan)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tier-move-not-rehearsed"));
        Instant payday = LocalDate.now(VN).plusMonths(1).withDayOfMonth(28).atTime(9, 0).atZone(VN).toInstant();
        op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves",
                "{\"toCluster\":\"" + ded + "\",\"plannedStart\":\"" + payday + "\",\"reason\":\"Enterprise\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-payroll-window"));

        // rehearsal: any day, never freezes, counts checked, ends DONE without touching the tenant
        String rehearsal = id(op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves",
                "{\"toCluster\":\"" + ded + "\",\"plannedStart\":\"" + payday
                        + "\",\"rehearsal\":true,\"reason\":\"Rehearsal\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLANNED"))
                .andExpect(jsonPath("$.toTier").value("DEDICATED"))
                .andExpect(jsonPath("$.maxDowntimeMinutes").value(240)));
        op("POST", "/api/v1/platform/ops/tier-moves/" + rehearsal + "/freeze", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tier-move-rehearsal-no-freeze"));
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        op("POST", "/api/v1/platform/ops/tier-moves/" + rehearsal + "/verify",
                "{\"copyStartedAt\":\"" + now + "\",\"copyFinishedAt\":\"" + now.plusSeconds(600)
                        + "\",\"sourceCounts\":{\"core.user_account\":2,\"saas.tenant_branding\":1},"
                        + "\"targetCounts\":{\"core.user_account\":2}}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-counts-differ"))
                .andExpect(jsonPath("$.differences[0].table").value("saas.tenant_branding"))
                .andExpect(jsonPath("$.differences[0].source").value(1));
        assertThat(counts(t.id())).contains("core.user_account");
        op("POST", "/api/v1/platform/ops/tier-moves/" + rehearsal + "/verify", verifyBody(t.id(), now, 75))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFIED"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + rehearsal + "/switch", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.downtimeMinutes").value(75))
                .andExpect(jsonPath("$.withinWindow").value(true));
        assertThat(ADMIN.queryForObject("select tier from saas.tenant where id = ?", String.class, t.id()))
                .isEqualTo("SHARED");

        // the real move
        String move = id(op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves", plan)
                .andExpect(status().isCreated()));
        op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves", plan)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tier-move-open"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/verify", verifyBody(t.id(), now, 10))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("tier-move-wrong-step"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/freeze", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FROZEN"));
        assertThat(ADMIN.queryForObject("select state from saas.tenant_placement where tenant_id = ? and retired_at is null",
                String.class, t.id())).isEqualTo("MOVING");

        // frozen: reads work, writes refused
        mvc.perform(get("/api/v1/saas/white-label").with(as(t.admin()))).andExpect(status().isOk());
        mvc.perform(put("/api/v1/saas/white-label/branding").with(as(t.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"productName\":\"Acme\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("tenant-read-only"));

        // the copy must start after the freeze
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/verify",
                verifyBody(t.id(), now.minusSeconds(3600), 10))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-copy-before-freeze"));
        Instant afterFreeze = Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.SECONDS);
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/verify", verifyBody(t.id(), afterFreeze, 20))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFIED"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/switch", "{}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-identity-step"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/switch",
                "{\"identityStep\":\"realm yhrm-t-acme created from the shared realm, members migrated (runbook §5)\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.withinWindow").value(true));

        assertThat(ADMIN.queryForObject("select tier from saas.tenant where id = ?", String.class, t.id()))
                .isEqualTo("DEDICATED");
        assertThat(ADMIN.queryForList("""
                select cluster_id || ':' || tier || ':' || state from saas.tenant_placement where tenant_id = ?
                 order by placed_at""", String.class, t.id()))
                .containsExactly("pool-hcm-01:SHARED:RETIRED", ded + ":DEDICATED:ACTIVE");
        mvc.perform(put("/api/v1/saas/white-label/branding").with(as(t.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"productName\":\"Acme\"}"))
                .andExpect(status().isOk());

        // a dedicated cluster holds one tenant; a cluster with tenants cannot retire
        Tenant other = tenant("tm2", "pool-hcm-01");
        op("POST", "/api/v1/platform/ops/tenants/" + other.id() + "/tier-moves",
                "{\"toCluster\":\"" + ded + "\",\"plannedStart\":\"" + allowedStart()
                        + "\",\"rehearsal\":true,\"reason\":\"Try\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dedicated-cluster-not-empty"));
        op("PUT", "/api/v1/platform/ops/clusters/" + ded + "/status", "{\"status\":\"RETIRED\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("cluster-not-empty"));

        assertThat(ADMIN.queryForList("""
                select action from saas.platform_audit_event where tenant_id = ? and action like 'TIER_MOVE_%'
                 order by id""", String.class, t.id()))
                .containsExactly("TIER_MOVE_PLANNED", "TIER_MOVE_VERIFIED",
                        "TIER_MOVE_REHEARSED", "TIER_MOVE_PLANNED", "TIER_MOVE_FROZEN", "TIER_MOVE_VERIFIED",
                        "TIER_MOVE_SWITCHED");
    }

    @Test
    void aFrozenMoveRollsBackAndASlowRehearsalBlocksTheMove() throws Exception {
        String sfx = UUID.randomUUID().toString().substring(0, 8);
        String pool2 = "pool-" + sfx;
        op("POST", "/api/v1/platform/ops/clusters", "{\"id\":\"" + pool2 + "\",\"kind\":\"POOL\",\"capacityEmployees\":100000}")
                .andExpect(status().isCreated());
        Tenant t = tenant("tmr", "pool-hcm-01");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        // a rehearsal whose copy took 5 h: the real move is refused
        String slow = id(op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves",
                "{\"toCluster\":\"" + pool2 + "\",\"plannedStart\":\"" + now + "\",\"rehearsal\":true,\"reason\":\"Rehearsal 1\"}"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + slow + "/verify", verifyBody(t.id(), now, 300))
                .andExpect(status().isOk());
        op("POST", "/api/v1/platform/ops/tier-moves/" + slow + "/switch", null)
                .andExpect(jsonPath("$.withinWindow").value(false));
        String plan = "{\"toCluster\":\"" + pool2 + "\",\"plannedStart\":\"" + allowedStart() + "\",\"reason\":\"Rebalance\"}";
        op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves", plan)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-rehearsal-too-slow"));

        // a faster rehearsal, then the move is frozen and rolled back
        String fast = id(op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves",
                "{\"toCluster\":\"" + pool2 + "\",\"plannedStart\":\"" + now + "\",\"rehearsal\":true,\"reason\":\"Rehearsal 2\"}"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + fast + "/verify", verifyBody(t.id(), now, 40));
        op("POST", "/api/v1/platform/ops/tier-moves/" + fast + "/switch", null).andExpect(status().isOk());
        String move = id(op("POST", "/api/v1/platform/ops/tenants/" + t.id() + "/tier-moves", plan)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.toTier").value("SHARED")));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/freeze", null).andExpect(status().isOk());
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/rollback", "{}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("tier-move-note-required"));
        op("POST", "/api/v1/platform/ops/tier-moves/" + move + "/rollback", "{\"note\":\"Import failed on target\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ROLLED_BACK"));
        assertThat(ADMIN.queryForObject("select maintenance_mode from saas.tenant where id = ?", String.class, t.id()))
                .isNull();
        assertThat(ADMIN.queryForObject("""
                select cluster_id || ':' || state from saas.tenant_placement where tenant_id = ? and retired_at is null""",
                String.class, t.id())).isEqualTo("pool-hcm-01:ACTIVE");
        mvc.perform(put("/api/v1/saas/white-label/branding").with(as(t.admin()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"productName\":\"Acme\"}"))
                .andExpect(status().isOk());
        op("GET", "/api/v1/platform/ops/tier-moves?tenantId=" + t.id(), null)
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].outcomeNote").value("Import failed on target"));
    }
}
