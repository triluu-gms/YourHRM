package vn.yourhrm.attendance.internal.infra.schedule;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code att.day_swap} (BR-ATT-004). Every method runs inside the caller's T&amp;A transaction. */
@Component
public class DaySwapStore {

    public record SwapData(UUID legalEntityId, UUID locationId, String employeeCategoryCode, LocalDate offDate,
            LocalDate workDate, String nameVi, String nameEn, String reasonText, String legalRef) {
    }

    public record SwapRow(UUID id, SwapData data, String status, String cancelReason, int version) {

        /** Does the swap apply to an employee of {@code legalEntityId} at {@code locationId} in {@code category}? */
        public boolean appliesTo(UUID legalEntityId, UUID locationId, String category) {
            return "ACTIVE".equals(status) && data.legalEntityId().equals(legalEntityId)
                    && (data.locationId() == null || data.locationId().equals(locationId))
                    && (data.employeeCategoryCode() == null || data.employeeCategoryCode().equals(category));
        }

        /** 0..2: how narrow the swap is (the most specific matching swap of a date wins). */
        public int specificity() {
            return (data.locationId() == null ? 0 : 1) + (data.employeeCategoryCode() == null ? 0 : 1);
        }
    }

    private static final String COLUMNS = """
            select id, legal_entity_id, location_id, employee_category_code, off_date, work_date, name_vi, name_en,
                   reason_text, legal_ref, status, cancel_reason, version
              from att.day_swap
            """;

    private final AttDb db;

    public DaySwapStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** Swaps of {@code legalEntityId} (any when null) with a side in {@code [from, to]}. */
    public List<SwapRow> list(UUID legalEntityId, LocalDate from, LocalDate to, boolean includeCancelled) {
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (off_date between :f and :to or work_date between :f and :to)
                           and (:all or status = 'ACTIVE')
                         order by off_date, id""")
                .param("t", tenant()).param("le", legalEntityId).param("f", from).param("to", to)
                .param("all", includeCancelled).query(DaySwapStore::row).list();
    }

    /** Active swaps of any of {@code legalEntityIds} with a side in {@code [from, to]} (schedule resolution). */
    public List<SwapRow> active(Collection<UUID> legalEntityIds, LocalDate from, LocalDate to) {
        if (legalEntityIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and legal_entity_id in (:les) and status = 'ACTIVE'
                           and (off_date between :f and :to or work_date between :f and :to)""")
                .param("t", tenant()).param("les", legalEntityIds).param("f", from).param("to", to)
                .query(DaySwapStore::row).list();
    }

    public Optional<SwapRow> find(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(DaySwapStore::row).optional();
    }

    public UUID insert(SwapData d) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into att.day_swap (tenant_id, id, legal_entity_id, location_id, employee_category_code,
                                   off_date, work_date, name_vi, name_en, reason_text, legal_ref, created_by, updated_by)
                            values (:t, :id, :le, :loc, :cat, :off, :work, :vi, :en, :reason, :ref, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("le", d.legalEntityId()).param("loc", d.locationId())
                    .param("cat", d.employeeCategoryCode()).param("off", d.offDate()).param("work", d.workDate())
                    .param("vi", d.nameVi()).param("en", d.nameEn()).param("reason", d.reasonText())
                    .param("ref", d.legalRef()).param("by", TenantContext.current().userAccountId()).update();
        } catch (DataIntegrityViolationException e) {
            throw StoreErrors.translate(e, "day_swap_", "day-swap-overlap",
                    "An active day swap of the same scope already uses one of these dates");
        }
        return id;
    }

    /** @return false when {@code version} is stale or the swap is not active */
    public boolean cancel(UUID id, String reason, int version) {
        return db.jdbc().sql("""
                        update att.day_swap set status = 'CANCELLED', cancel_reason = :r, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'ACTIVE'""")
                .param("r", reason).param("by", TenantContext.current().userAccountId()).param("t", tenant())
                .param("id", id).param("v", version).update() == 1;
    }

    /** Is a day of {@code legalEntityId} on one of {@code dates} in a CLOSED / LOCKED attendance period? */
    public boolean inFrozenPeriod(UUID legalEntityId, Collection<LocalDate> dates) {
        return db.jdbc().sql("""
                        select exists (select 1 from att.attendance_period p
                                        where p.tenant_id = :t and p.legal_entity_id = :le
                                          and p.status in ('CLOSED','LOCKED')
                                          and exists (select 1 from unnest(cast(:ds as date[])) d
                                                       where d between p.period_start and p.period_end))""")
                .param("t", tenant()).param("le", legalEntityId)
                .param("ds", "{" + String.join(",", dates.stream().map(LocalDate::toString).toList()) + "}")
                .query(Boolean.class).single();
    }

    private static SwapRow row(ResultSet rs, int n) throws SQLException {
        return new SwapRow(rs.getObject(1, UUID.class), new SwapData(rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                rs.getObject(6, LocalDate.class), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getString(10)), rs.getString(11), rs.getString(12), rs.getInt(13));
    }
}
