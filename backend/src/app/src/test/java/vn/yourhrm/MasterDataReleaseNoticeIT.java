package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnit;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Bank;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeList;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeValue;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Release;
import vn.yourhrm.core.internal.application.MasterDataReleaseNoticeService;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.support.FlakyRetiredReferences;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/** BR-CORE-087: release changes recorded, notices per tenant with references to retired values, acknowledgement. */
class MasterDataReleaseNoticeIT extends IntegrationTest {

    static final String S = Long.toString(System.nanoTime() % 1_000_000_000L, 36).toUpperCase();
    static final long R1 = 2_000_000_000L + System.nanoTime() % 1_000_000_000L;
    static final LocalDate FROM = LocalDate.of(2000, 1, 1);
    static final LocalDate CUT = LocalDate.of(2026, 7, 1);

    @Autowired
    MasterDataReleaseLoader loader;

    @Autowired
    MasterDataReleaseNoticeService notices;

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    private static String job(UUID tenant, long releaseNo, String column) {
        return ADMIN.queryForObject("""
                select j.%s::text from saas.job j
                  join core.outbox_event o on o.id = (j.payload ->> 'event_id')::uuid
                 where j.tenant_id = ? and j.job_type = 'bus.Deliver'
                   and j.payload ->> 'consumer' = 'core.MasterDataReleaseNotice'
                   and o.payload ->> 'releaseNo' = ?""".formatted(column), String.class, tenant,
                Long.toString(releaseNo));
    }

    private static int notices(UUID tenant, long releaseNo) {
        return ADMIN.queryForObject("""
                select count(*) from core.master_data_release_notice where tenant_id = ? and release_no = ?""",
                Integer.class, tenant, releaseNo);
    }

    /** CORE-P2-28: one job per tenant on the job queue; a failing tenant is retried / parked alone. */
    @Test
    void eachTenantGetsItsOwnRetriedNoticeJob() throws Exception {
        long base = R1 + 100;
        String code = "Q" + S;
        loader.load(ADMIN.getDataSource(), release(base,
                List.of(new AdminUnit(code, "PROVINCE", "Tỉnh " + code, null, null, FROM, null, null, null)),
                List.of(), List.of()));
        relay.drain(500);
        worker.drain(50);

        UUID a = FIX.tenant("mdr-job-a");
        UUID b = FIX.tenant("mdr-job-b");
        UUID flaky = FIX.tenant("mdr-job-flaky");
        UUID broken = FIX.tenant("mdr-job-broken");
        for (UUID t : List.of(a, b, flaky, broken)) {
            FIX.owner(t);
        }
        FlakyRetiredReferences.failFor(flaky, 1);
        FlakyRetiredReferences.failFor(broken, -1);
        try {
            long next = base + 1; // the province is retired: every tenant's notice asks the modules for references
            loader.load(ADMIN.getDataSource(), release(next,
                    List.of(new AdminUnit(code, "PROVINCE", "Tỉnh " + code, null, null, FROM, CUT, null, null)),
                    List.of(), List.of()));
            for (UUID t : List.of(a, b, flaky, broken)) {
                assertThat(ADMIN.queryForObject("""
                        select count(*) from core.outbox_event where tenant_id = ? and event_type = ?
                           and payload ->> 'releaseNo' = ?""", Integer.class, t,
                        MasterDataReleaseNoticeService.NOTICE_REQUESTED, Long.toString(next))).isEqualTo(1);
                assertThat(notices(t, next)).isZero();
            }
            // a second announcement of the same release queues nothing more
            assertThat(notices.enqueue(next)).isZero();

            relay.drain(500);
            for (UUID t : List.of(a, b, flaky, broken)) {
                assertThat(job(t, next, "state")).isEqualTo("READY");   // one bus.Deliver job per tenant
            }
            worker.drain(50);
            assertThat(notices(a, next)).isEqualTo(1);
            assertThat(notices(b, next)).isEqualTo(1);
            assertThat(job(a, next, "attempts")).isEqualTo("1");
            // the flaky tenant failed once and succeeded on the retry
            assertThat(notices(flaky, next)).isEqualTo(1);
            assertThat(job(flaky, next, "state")).isEqualTo("SUCCEEDED");
            assertThat(job(flaky, next, "attempts")).isEqualTo("2");
            // the broken tenant is parked DEAD after the last attempt; nobody else waited for it
            assertThat(notices(broken, next)).isZero();
            assertThat(job(broken, next, "state")).isEqualTo("DEAD");
            assertThat(job(broken, next, "last_error")).contains("flaky references told to fail");

            // the daily catch-up stays the safety net once the cause is fixed
            FlakyRetiredReferences.heal(broken);
            notices.catchUp(30);
            assertThat(notices(broken, next)).isEqualTo(1);
            for (UUID t : List.of(a, b, flaky)) {
                assertThat(notices(t, next)).isEqualTo(1);
            }
        } finally {
            FlakyRetiredReferences.heal(flaky);
            FlakyRetiredReferences.heal(broken);
        }
    }

    private static Release release(long no, List<AdminUnit> units, List<Bank> banks, List<CodeValue> values) {
        return new Release(no, "Release " + no + " " + S, CUT, Instant.parse("2026-06-20T00:00:00Z"), List.of(),
                List.of(), units, List.of(), banks, List.of(),
                values.isEmpty() ? List.of() : List.of(new CodeList("L_" + S, "Danh mục", "List", false, false, "core")),
                values);
    }

    @Test
    void retiredValuesAreReportedToEveryTenantThatUsesThem() throws Exception {
        // release 1: a province and a commune, a bank, a code value
        loader.load(ADMIN.getDataSource(), release(R1,
                List.of(new AdminUnit("P" + S, "PROVINCE", "Tỉnh " + S, null, null, FROM, null, null, null),
                        new AdminUnit("C" + S, "COMMUNE", "Xã " + S, null, "P" + S, FROM, null, null, null)),
                List.of(new Bank("K" + S, null, null, "BK-" + S, "Ngân hàng " + S, null, true)),
                List.of(new CodeValue("L_" + S, "A", "Giá trị A", "A", 1, Map.of(), true, null, null))));
        assertThat(ADMIN.queryForList("select change_type from core.master_data_release_change where release_no = ?",
                String.class, R1)).hasSize(4).containsOnly("ADDED");

        UUID tenant = FIX.tenant("mdr");
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        UUID loc = FIX.location(tenant, le, "HN");
        ADMIN.update("update core.location_version set admin_unit_code = ? where tenant_id = ? and location_id = ?",
                "C" + S, tenant, loc);
        ADMIN.update("""
                insert into core.legal_entity_bank_account (tenant_id, legal_entity_id, bank_code, account_no_enc,
                       account_no_last4, account_name, purpose)
                values (?, ?, ?, '\\x00'::bytea, '1234', 'CTY TEST', 'SALARY')""", tenant, le, "K" + S);
        UUID untouched = FIX.tenant("mdr-other");
        TestUser otherOwner = FIX.owner(untouched);

        // release 2: the commune merges into a new one, the bank stops, the code value is retired, a label changes
        long r2 = R1 + 1;
        loader.load(ADMIN.getDataSource(), release(r2,
                List.of(new AdminUnit("P" + S, "PROVINCE", "Thành phố " + S, null, null, FROM, null, null, null),
                        new AdminUnit("C" + S, "COMMUNE", "Xã " + S, null, "P" + S, FROM, CUT, "N" + S, null),
                        new AdminUnit("N" + S, "COMMUNE", "Phường Mới " + S, null, "P" + S, CUT, null, null, null)),
                List.of(new Bank("K" + S, null, null, "BK-" + S, "Ngân hàng " + S, null, false)),
                List.of(new CodeValue("L_" + S, "A", "Giá trị A", "A", 1, Map.of(), false, null, null))));
        assertThat(ADMIN.queryForList("""
                select dataset || ':' || item_code || ':' || change_type from core.master_data_release_change
                 where release_no = ?""", String.class, r2))
                .containsExactlyInAnyOrder("ADMIN_UNIT:P" + S + ":CHANGED", "ADMIN_UNIT:C" + S + ":RETIRED",
                        "ADMIN_UNIT:N" + S + ":ADDED", "BANK:K" + S + ":RETIRED", "CODE_VALUE:L_" + S + "/A:RETIRED");

        // CORE-P2-28: the listener only queued one job per tenant; the bus builds the notices
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.master_data_release_notice where tenant_id in (?, ?) and release_no = ?""",
                Integer.class, tenant, untouched, r2)).isZero();
        relay.drain(500);
        worker.drain(50);
        // announced to both tenants (only the first one has references)
        Map<String, Object> notice = ADMIN.queryForMap("""
                select retired_reference_count, retired_references::text refs from core.master_data_release_notice
                 where tenant_id = ? and release_no = ?""", tenant, r2);
        assertThat(notice.get("retired_reference_count")).isEqualTo(2);
        assertThat((String) notice.get("refs")).contains("core.location", "\"replacedBy\": \"N" + S + "\"",
                "core.legal_entity_bank_account", "*1234").doesNotContain("\\x00");
        assertThat(ADMIN.queryForObject("""
                select retired_reference_count from core.master_data_release_notice where tenant_id = ? and release_no = ?""",
                Integer.class, untouched, r2)).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'core.MasterDataReleaseNotice'
                   and recipient_user_id = ?""", Integer.class, tenant, owner.userId())).isGreaterThanOrEqualTo(1);

        // idempotent: the catch-up finds nothing new for these tenants
        notices.catchUp(30);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.master_data_release_notice where tenant_id = ? and release_no = ?""",
                Integer.class, tenant, r2)).isEqualTo(1);

        mvc.perform(get("/api/v1/core/master-data-releases").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.releaseNo == " + r2 + ")].retiredReferenceCount").value(2))
                .andExpect(jsonPath("$[?(@.releaseNo == " + r2 + ")].changeCounts.RETIRED").value(3));
        mvc.perform(get("/api/v1/core/master-data-releases/" + r2).with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.changes.length()").value(5))
                .andExpect(jsonPath("$.retiredReferences.length()").value(2));
        mvc.perform(get("/api/v1/core/master-data-releases/" + r2).with(as(otherOwner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.retiredReferences.length()").value(0));
        mvc.perform(post("/api/v1/core/master-data-releases/" + r2 + "/acknowledge").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acknowledgedAt").isNotEmpty());

        TestUser plain = FIX.user(tenant, "plain@test.local");
        UUID role = FIX.role(tenant, "NOTHING", false, "core.audit.view");
        FIX.assign(plain, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(get("/api/v1/core/master-data-releases").with(as(plain))).andExpect(status().isForbidden());
    }
}
