package vn.yourhrm.people.internal.application.expense;

import static vn.yourhrm.people.internal.application.expense.ExpenseSupport.tenant;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.BusinessTripFeed;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.internal.domain.expense.ExpenseRules;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.integration.HrInbox;
import vn.yourhrm.shared.common.error.ApiException;

/** Projection of T&amp;A's approved business trips (BR-PPL-113); see {@link BusinessTripFeed}. */
@Service
public class BusinessTripProjection implements BusinessTripFeed {

    static final String CONSUMER = "hr.inbox.att.BusinessTripApproved";
    static final Set<String> CANCELLING = Set.of("CANCELLED", "REJECTED", "WITHDRAWN", "DELETED");

    public record TripView(UUID id, UUID employmentId, UUID legalEntityId, LocalDate startDate, LocalDate endDate,
            String startPart, String endPart, String destination, boolean overseas, String countryCode,
            UUID costCentreId, String status, BigDecimal days) {
    }

    private final HrDb db;
    private final HrInbox inbox;

    public BusinessTripProjection(HrDb db, HrInbox inbox) {
        this.db = db;
        this.inbox = inbox;
    }

    @Override
    @HrTransactional
    public Outcome businessTripChanged(UUID eventId, TripChange c) {
        return inbox.handle(CONSUMER, eventId, "att.BusinessTripApproved", () -> {
            if (c.tripId() == null) {
                throw ApiException.unprocessable("trip-id-required", "The event carries no trip id");
            }
            if (c.status() != null && CANCELLING.contains(c.status().toUpperCase(Locale.ROOT))) {
                return db.jdbc().sql("""
                                update hr.expense_business_trip set status = 'CANCELLED', source_event_id = :ev
                                 where tenant_id = :t and id = :id and status <> 'CANCELLED'""")
                        .param("ev", eventId).param("t", tenant()).param("id", c.tripId()).update() > 0;
            }
            if (c.employmentId() == null || c.startDate() == null || c.endDate() == null
                    || c.endDate().isBefore(c.startDate())) {
                throw ApiException.unprocessable("invalid-trip", "The trip needs an employment and a valid period");
            }
            db.jdbc().sql("""
                            insert into hr.expense_business_trip (tenant_id, id, employment_id, legal_entity_id,
                                   start_date, end_date, start_part, end_part, destination, is_overseas,
                                   country_code, cost_centre_id, status, source_event_id)
                            values (:t, :id, :e, :le, :s, :end, :sp, :ep, :dst, :ov, :cc, :ccn, 'APPROVED', :ev)
                            on conflict (tenant_id, id) do update set employment_id = excluded.employment_id,
                                   legal_entity_id = excluded.legal_entity_id, start_date = excluded.start_date,
                                   end_date = excluded.end_date, start_part = excluded.start_part,
                                   end_part = excluded.end_part, destination = excluded.destination,
                                   is_overseas = excluded.is_overseas, country_code = excluded.country_code,
                                   cost_centre_id = excluded.cost_centre_id, status = 'APPROVED',
                                   source_event_id = excluded.source_event_id""")
                    .param("t", tenant()).param("id", c.tripId()).param("e", c.employmentId())
                    .param("le", c.legalEntityId()).param("s", c.startDate()).param("end", c.endDate())
                    .param("sp", part(c.startPart())).param("ep", part(c.endPart())).param("dst", c.destination())
                    .param("ov", c.overseas()).param("cc", c.countryCode()).param("ccn", c.costCentreId())
                    .param("ev", eventId).update();
            return true;
        });
    }

    private static String part(String p) {
        String v = p == null ? "FULL" : p.toUpperCase(Locale.ROOT);
        return Set.of("FULL", "AM", "PM").contains(v) ? v : "FULL";
    }

    @HrTransactional(readOnly = true)
    public List<TripView> ofEmployments(List<UUID> employmentIds) {
        if (employmentIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select * from hr.expense_business_trip where tenant_id = :t and employment_id in (:e)
                         order by start_date desc""")
                .param("t", tenant()).param("e", employmentIds).query((rs, n) -> trip(rs)).list();
    }

    TripView trip(UUID id) {
        return db.jdbc().sql("select * from hr.expense_business_trip where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> trip(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Business trip", id));
    }

    private static TripView trip(ResultSet rs) throws SQLException {
        LocalDate s = ExpenseSupport.date(rs, "start_date");
        LocalDate e = ExpenseSupport.date(rs, "end_date");
        return new TripView(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), s, e, rs.getString("start_part"),
                rs.getString("end_part"), rs.getString("destination"), rs.getBoolean("is_overseas"),
                rs.getString("country_code"), rs.getObject("cost_centre_id", UUID.class), rs.getString("status"),
                ExpenseRules.tripDays(s, e, rs.getString("start_part"), rs.getString("end_part")));
    }
}
