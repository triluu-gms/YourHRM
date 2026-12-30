package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.application.WorkflowSlaClock;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** BR-CORE-057 / C-14 (P2C Dev1): workflow SLAs count working days of T&amp;A's holiday calendar. */
class WorkflowSlaCalendarIT extends IntegrationTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @Autowired
    WorkflowSlaClock sla;

    @Test
    void aHolidayOfTheLegalEntitysCalendarIsNotAWorkingDay() throws Exception {
        UUID tenant = FIX.tenant("wf-sla-cal");
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "SLA-LE");
        UUID other = FIX.legalEntity(tenant, "SLA-LE2");
        LocalDate friday = LocalDate.of(2027, 4, 30);
        LocalDate monday = friday.plusDays(3);
        UUID cal = Ids.newId();
        ADMIN.update("""
                insert into att.holiday_calendar (tenant_id, id, code, name_vi, name_en, source)
                values (?, ?, 'SLA-HC', 'Lịch lễ', 'Holidays', 'CUSTOM')""", tenant, cal);
        ADMIN.update("""
                insert into att.holiday_date (tenant_id, calendar_id, holiday_date, day_type, holiday_code, name_vi)
                values (?, ?, ?, 'PUBLIC', 'LABOUR', 'Quốc tế lao động')""", tenant, cal, monday);
        ADMIN.update("""
                insert into att.holiday_calendar_assignment (tenant_id, calendar_id, legal_entity_id, valid_from)
                values (?, ?, ?, date '2020-01-01')""", tenant, cal, le);

        Instant assigned = friday.atTime(16, 0).atZone(VN).toInstant();
        Instant due = TenantContext.callWith(new TenantContext(tenant, owner.userId(), owner.identityId().toString(),
                "t", "vi-VN"), () -> sla.due(assigned, 2, le, null));
        Instant dueOther = TenantContext.callWith(new TenantContext(tenant, owner.userId(),
                owner.identityId().toString(), "t", "vi-VN"), () -> sla.due(assigned, 2, other, null));
        Instant dueNoLe = TenantContext.callWith(new TenantContext(tenant, owner.userId(),
                owner.identityId().toString(), "t", "vi-VN"), () -> sla.due(assigned, 2, null, null));

        // 1 h on Friday, the Monday holiday skipped, 1 h on Tuesday
        assertThat(due).isEqualTo(monday.plusDays(1).atTime(9, 0).atZone(VN).toInstant());
        // a legal entity without that calendar, or a request without one, works on Monday
        assertThat(dueOther).isEqualTo(monday.atTime(9, 0).atZone(VN).toInstant());
        assertThat(dueNoLe).isEqualTo(monday.atTime(9, 0).atZone(VN).toInstant());
    }
}
