package vn.yourhrm.recruitment.internal.requisition;

import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore.RequisitionRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The vacancy counters of a requisition ({@code filled_count + reserved_count <= vacancies}), for the offer and hire
 * slices (Dev3 offers and Dev4's hand-off call these; nothing else writes {@code rec.requisition}'s counters):
 * <ul>
 *   <li>{@link #reserve}: an offer was accepted (BR-REC-047), refused when no vacancy is left;</li>
 *   <li>{@link #releaseReservation}: an accepted offer was reneged / withdrawn before the start;</li>
 *   <li>{@link #fill}: People accepted the hire; the reservation becomes a filled vacancy and the last one fills the
 *       requisition (FILLED, {@code rec.RequisitionStatusChanged} FILLED; openings and postings come down);</li>
 *   <li>{@link #reopen}: People cancelled the hire (no-show): the vacancy opens again, a FILLED requisition is
 *       APPROVED again.</li>
 * </ul>
 * Each runs in the caller's Recruitment transaction (or its own) and locks the requisition row.
 */
@Component
public class RequisitionVacancies {

    private static final Set<String> LIVE = Set.of("APPROVED", "ON_HOLD");

    private final RequisitionStore store;
    private final RequisitionService requisitions;

    public RequisitionVacancies(RequisitionStore store, RequisitionService requisitions) {
        this.store = store;
        this.requisitions = requisitions;
    }

    /** The counters and status of a requisition. */
    public record Counters(int vacancies, int filled, int reserved, String status) {
    }

    @RecTransactional(readOnly = true)
    public Counters counters(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, false);
        return new Counters(r.vacancies(), r.filledCount(), r.reservedCount(), r.status());
    }

    /** Free vacancies of the requisition now. */
    @RecTransactional(readOnly = true)
    public int available(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, false);
        return LIVE.contains(r.status()) ? r.openVacancies() : 0;
    }

    @RecTransactional
    public void reserve(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, true);
        if (!LIVE.contains(r.status()) || r.openVacancies() < 1) {
            throw ApiException.conflict("no-vacancy-left",
                    "Requisition " + r.code() + " has no free vacancy (" + r.status() + ")");
        }
        store.counters(r.id(), r.filledCount(), r.reservedCount() + 1, r.status());
    }

    @RecTransactional
    public void releaseReservation(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, true);
        if (r.reservedCount() < 1) {
            throw ApiException.conflict("no-reservation", "Requisition " + r.code() + " has no reserved vacancy");
        }
        store.counters(r.id(), r.filledCount(), r.reservedCount() - 1, r.status());
    }

    @RecTransactional
    public void fill(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, true);
        int reserved = Math.max(0, r.reservedCount() - 1);
        int filled = r.filledCount() + 1;
        if (filled + reserved > r.vacancies()) {
            throw ApiException.conflict("no-vacancy-left", "Requisition " + r.code() + " is already filled");
        }
        boolean full = filled == r.vacancies() && LIVE.contains(r.status());
        store.counters(r.id(), filled, reserved, full ? "FILLED" : r.status());
        if (full) {
            requisitions.publish(store.find(r.id()).orElseThrow(), "FILLED");
        }
    }

    @RecTransactional
    public void reopen(UUID requisitionId) {
        RequisitionRow r = row(requisitionId, true);
        if (r.filledCount() < 1) {
            throw ApiException.conflict("nothing-filled", "Requisition " + r.code() + " has no filled vacancy");
        }
        boolean wasFilled = "FILLED".equals(r.status());
        store.counters(r.id(), r.filledCount() - 1, r.reservedCount(), wasFilled ? "APPROVED" : r.status());
        if (wasFilled) {
            requisitions.publish(store.find(r.id()).orElseThrow(), "REOPENED");
        }
    }

    private RequisitionRow row(UUID id, boolean lock) {
        return (lock ? store.findForUpdate(id) : store.find(id))
                .orElseThrow(() -> ApiException.notFound("Requisition", id));
    }
}
