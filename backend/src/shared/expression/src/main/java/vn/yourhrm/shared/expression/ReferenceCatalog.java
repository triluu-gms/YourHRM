package vn.yourhrm.shared.expression;

import java.util.List;
import java.util.Optional;

/**
 * The host's codes, consulted at compile time for every dependency argument (US-PAY-003: an unknown reference is
 * refused when the formula is saved, never discovered at run time).
 */
@FunctionalInterface
public interface ReferenceCatalog {

    /** A catalog that knows nothing (formulas that use no host references). */
    ReferenceCatalog EMPTY = (kind, code) -> Optional.empty();

    /**
     * The type of the value {@code code} of {@code kind} stands for (for example the type of an employee attribute,
     * or the value type of a lookup table), or empty when the code does not exist.
     */
    Optional<YflType> lookup(String kind, String code);

    /**
     * The typed parameters of a reference that takes some, for example the key types of a lookup table
     * (US-PAY-004: {@code LOOKUP} with typed keys). Empty for plain references.
     */
    default List<YflType> parameters(String kind, String code) {
        return List.of();
    }
}
