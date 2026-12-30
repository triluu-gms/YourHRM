package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.attendance.internal.application.privacy.AttendanceDsrCoverage;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C Dev7 (BR-SAAS-081): every table of {@code att} with personal data (a person / employment key column, or a column
 * or table classified pii:P2 / pii:P3) is covered by T&amp;A's DSR handler ({@link AttendanceDsrCoverage}), every
 * exported section is a covered table, and the P2 additions (schedule / policy assignments, OT cap ledger ...) are in
 * the package; erasure retains every RETAINED_LEGAL table.
 */
class AttendanceDsrCoverageIT extends TaPhase2Dev4Base {

    static final String SUBJECT_KEY = "^(person_id|employment_id|[a-z_]+_person_id|[a-z_]+_employment_id)$";

    @Autowired
    List<DataSubjectRequestHandler> handlers;

    DataSubjectRequestHandler att() {
        return handlers.stream().filter(h -> "att".equals(h.module())).findFirst().orElseThrow();
    }

    @Test
    void everyPersonalTableOfAttIsCoveredByTheDsrHandler() {
        Set<String> personal = new TreeSet<>(ADMIN.queryForList("""
                select distinct n.nspname || '.' || t.relname
                  from pg_catalog.pg_class t
                  join pg_catalog.pg_namespace n on n.oid = t.relnamespace
                  join pg_catalog.pg_attribute a on a.attrelid = t.oid and a.attnum > 0 and not a.attisdropped
                 where n.nspname = 'att' and t.relkind in ('r', 'p') and not t.relispartition
                   and t.relname not like 'flyway%' and t.relname not in ('outbox_event', 'inbox_message')
                   and (a.attname ~ ? or col_description(t.oid, a.attnum) ~ '^pii:P[23]'
                        or obj_description(t.oid, 'pg_class') ~ 'pii:P[23]')""", String.class, SUBJECT_KEY));
        assertThat(personal).contains("att.raw_punch", "att.leave_request", "att.punch_selfie");
        assertThat(AttendanceDsrCoverage.TABLES.keySet())
                .as("att tables with personal data not covered by AttendanceDsrHandler (add them to"
                        + " AttendanceDsrCoverage)")
                .containsAll(personal);
        Set<String> existing = new TreeSet<>(ADMIN.queryForList("""
                select n.nspname || '.' || t.relname from pg_catalog.pg_class t
                  join pg_catalog.pg_namespace n on n.oid = t.relnamespace
                 where n.nspname = 'att' and t.relkind in ('r', 'p')""", String.class));
        assertThat(existing).as("AttendanceDsrCoverage names a table that does not exist")
                .containsAll(AttendanceDsrCoverage.TABLES.keySet());
    }

    @Test
    void theP2SectionsAreExportedAndRetainedOnErasure() throws Exception {
        World w = world("att-p2c-dsr");
        punch(w, w.e(), MON, "08:00", "IN");
        UUID person = w.emp().personId();
        var att = att();
        var export = TenantContext.callWith(new TenantContext(w.tenant(), null, "dsr", null, null),
                () -> att.export(new Request(Ids.newId(), "DSR-C", "PERSON", person)));
        Map<String, List<Map<String, Object>>> data = export.data();
        assertThat(data).containsKeys("att.schedule_assignment", "att.raw_punch");
        assertThat(data.keySet().stream().filter(k -> !k.equals("att.leave_request.si_claim")))
                .allSatisfy(k -> assertThat(AttendanceDsrCoverage.TABLES.get(k)).as(k).isNotNull()
                        .extracting(AttendanceDsrCoverage.Treatment::export)
                        .isEqualTo(AttendanceDsrCoverage.EXPORTED));

        var outcome = TenantContext.callWith(new TenantContext(w.tenant(), null, "dsr", null, null),
                () -> att.erase(new Request(Ids.newId(), "DSR-CE", "PERSON", person)));
        assertThat(outcome.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(outcome.retained()).containsAll(AttendanceDsrCoverage.retained())
                .contains("att.shift_swap_request", "att.attendance_result", "att.enrolment_mapping");
        assertThat(ADMIN.queryForObject("select count(*) from att.schedule_assignment where tenant_id = ?",
                Integer.class, w.tenant())).isPositive();
    }
}
