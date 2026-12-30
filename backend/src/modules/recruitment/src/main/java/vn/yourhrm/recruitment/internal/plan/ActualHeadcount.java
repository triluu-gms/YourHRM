package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * Port for People C11: actual headcount and FTE per org unit × position of a legal entity on a date (BR-REC-002/005).
 * People publishes no aggregate HC API yet; {@link PeopleActualHeadcount} derives it from People's
 * {@code EmployeeDirectory}.
 */
public interface ActualHeadcount {

    /** Key of an actual-HC cell; {@code positionId} is null for employees without a position. */
    record Cell(UUID orgUnitId, UUID positionId) {
    }

    record Count(int hc, BigDecimal fte) {

        public static final Count ZERO = new Count(0, BigDecimal.ZERO);

        Count plus(BigDecimal moreFte) {
            return new Count(hc + 1, fte.add(moreFte == null ? BigDecimal.ONE : moreFte));
        }
    }

    /**
     * @return the counts, or {@link Result#available()} false when People cannot answer for the caller (no data
     *         scope on employees, People not installed)
     */
    Result count(UUID legalEntityId, LocalDate asOf);

    record Result(boolean available, Map<Cell, Count> cells) {

        public static Result unavailable() {
            return new Result(false, Map.of());
        }

        public Count get(UUID orgUnitId, UUID positionId) {
            return cells.getOrDefault(new Cell(orgUnitId, positionId), Count.ZERO);
        }
    }
}
