package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.core.api.ReorgRetroActivated;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * ATT-P2C-07: on {@code core.ReorgRetroActivated} T&amp;A only checks the configuration of the units people were moved
 * to and warns the holders of {@code att.period.close}; nothing is recomputed or copied, and a redelivered event does
 * not warn twice. Fixed past dates: nothing depends on today.
 */
class ReorgConfigCheckIT extends IntegrationTest {

    static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    static final LocalDate THROUGH = LocalDate.of(2026, 6, 30);

    @Autowired
    ApplicationEventPublisher events;

    @Test
    void aUnitLeftWithoutTheConfigurationItsPeopleHadIsReportedOnce() {
        UUID tenant = FIX.tenant("att-reorg-config");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        TestUser closerUser = FIX.user(tenant, "close-" + tenant.toString().substring(24) + "@test.local");
        UUID closeRole = FIX.role(tenant, "TA_CLOSE", false, AttendancePermissions.PERIOD_CLOSE);
        FIX.assign(closerUser, closeRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        TestUser otherCloser = FIX.user(tenant, "close2-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(otherCloser, closeRole, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);

        OrgUnit root = FIX.orgUnit(tenant, "ROOT", null, le, null, TestFixtures.EPOCH, null);
        OrgUnit oldUnit = FIX.orgUnit(tenant, "OLD", root, le, null, TestFixtures.EPOCH, null);
        OrgUnit bare = FIX.orgUnit(tenant, "NEW-BARE", root, le, null, TestFixtures.EPOCH, null);
        OrgUnit configured = FIX.orgUnit(tenant, "NEW-OK", root, le, null, TestFixtures.EPOCH, null);

        // the old unit has its own late / early policy and schedule rule; NEW-OK has both, NEW-BARE has none
        UUID set = Ids.newId();
        ADMIN.update("""
                insert into att.policy_set (tenant_id, id, policy_kind, code, name_vi) values (?, ?, 'TOLERANCE', 'T1', 'Đi muộn')""",
                tenant, set);
        UUID pattern = pattern(tenant);
        for (OrgUnit u : List.of(oldUnit, configured)) {
            ADMIN.update("""
                    insert into att.policy_assignment (tenant_id, policy_kind, policy_set_id, target_type, org_unit_id,
                           valid_from) values (?, 'TOLERANCE', ?, 'ORG_UNIT', ?, date '2020-01-01')""",
                    tenant, set, u.id());
            ADMIN.update("""
                    insert into att.schedule_assignment_rule (tenant_id, code, priority, legal_entity_id, org_unit_id,
                           pattern_id, valid_from) values (?, ?, 10, ?, ?, ?, date '2020-01-01')""",
                    tenant, "R-" + u.id().toString().substring(24), le, u.id(), pattern);
        }

        UUID pkg = Ids.newId();
        ADMIN.update("""
                insert into core.reorg_package (tenant_id, id, code, name, effective_date, is_retro, status)
                values (?, ?, 'RO-ATT', 'Sáp nhập', ?, true, 'ACTIVE')""", tenant, pkg, FROM);
        for (OrgUnit to : List.of(bare, configured)) {
            ADMIN.update("""
                    insert into core.reorg_mapping (tenant_id, reorg_package_id, mapping_type, employment_id,
                           from_org_unit_id, to_org_unit_id, status) values (?, ?, 'EMPLOYEE', ?, ?, ?, 'APPLIED')""",
                    tenant, pkg, Ids.newId(), oldUnit.id(), to.id());
        }
        ReorgRetroActivated event = new ReorgRetroActivated(tenant, pkg, "RO-ATT", Set.of(le),
                Set.of(oldUnit.id(), bare.id(), configured.id()), FROM, THROUGH);
        TenantContext ctx = new TenantContext(tenant, closerUser.userId(), closerUser.identityId().toString(), "it",
                "vi");
        TenantContext.runWith(ctx, () -> events.publishEvent(event));

        List<Map<String, Object>> sent = notifications(tenant);
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().get("recipient_user_id")).isEqualTo(closerUser.userId());
        assertThat(sent.getFirst().get("source_ref_id")).isEqualTo(bare.id());
        assertThat((String) sent.getFirst().get("payload")).contains("RO-ATT", "NEW-BARE", "01/06/2026",
                "30/06/2026");
        assertThat(ADMIN.queryForObject("""
                select status from att.inbox_message where tenant_id = ? and consumer = 'att.ReorgConfigCheck'""",
                String.class, tenant)).isEqualTo("PROCESSED");

        // redelivered: nothing more (inbox), and no configuration was copied to the bare unit
        TenantContext.runWith(ctx, () -> events.publishEvent(event));
        assertThat(notifications(tenant)).hasSize(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.policy_assignment where tenant_id = ? and org_unit_id = ?""", Integer.class,
                tenant, bare.id())).isZero();
    }

    List<Map<String, Object>> notifications(UUID tenant) {
        return ADMIN.queryForList("""
                select recipient_user_id, source_ref_id, title || ' ' || body as payload from core.notification
                 where tenant_id = ? and event_code = 'att.ReorgUnitConfigMissing'""", tenant);
    }

    UUID pattern(UUID tenant) {
        UUID shift = Ids.newId();
        ADMIN.update("""
                insert into att.shift_definition (tenant_id, id, code, name_vi, start_time, end_time, std_hours)
                values (?, ?, 'OFFICE', 'Hành chính', time '08:00', time '17:00', 8)""", tenant, shift);
        UUID pattern = Ids.newId();
        ADMIN.update("""
                insert into att.schedule_pattern (tenant_id, id, code, name_vi, anchor_date, weekly_rest_days)
                values (?, ?, 'P5', 'Tuần 5 ngày', date '2020-01-06', '{6,7}')""", tenant, pattern);
        for (int i = 0; i < 7; i++) {
            ADMIN.update("""
                    insert into att.schedule_pattern_day (tenant_id, pattern_id, day_index, day_kind, shift_id)
                    values (?, ?, ?, ?, ?)""", tenant, pattern, i, i < 5 ? "WORK" : "REST", i < 5 ? shift : null);
        }
        return pattern;
    }
}
