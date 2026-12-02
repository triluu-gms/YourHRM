package vn.yourhrm.payroll.internal.application.formula;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.shared.expression.CompileResult;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.Limits;
import vn.yourhrm.shared.expression.ReferenceCatalog;
import vn.yourhrm.shared.expression.Yfl;
import vn.yourhrm.shared.expression.YflType;

/**
 * Compiled formula versions, cached (US-PAY-006). A PUBLISHED version's text never changes, so an entry is never
 * invalidated, only evicted (least recently used, bounded). The key includes the tenant: compiled trees are never
 * shared between tenants, even for identical text. The run kernel compiles each version once and evaluates it for
 * every employee.
 */
@Component
public class CompiledFormulaCache {

    /** Entries kept; a tenant has tens to hundreds of formula versions. */
    static final int CAPACITY = 10_000;

    record Key(UUID tenantId, UUID versionId, String languageVersion) {
    }

    /**
     * Insertion order = recency: a hit is re-inserted at the end, the eldest entry is dropped past the capacity. (Not
     * the access-order constructor, whose load factor is a float: payroll has none, NFR-PAY-002 ArchUnit rule.)
     */
    private final Map<Key, CompiledFormula> entries = new LinkedHashMap<Key, CompiledFormula>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, CompiledFormula> eldest) {
            return size() > CAPACITY;
        }
    };

    /**
     * The compiled version {@code versionId}: from the cache, or compiled now against {@code catalog} (asked only on
     * a miss). A version that no longer compiles (a reference was removed since it was published) is an
     * {@link IllegalStateException}: the run turns it into a run exception.
     */
    public CompiledFormula get(UUID tenantId, UUID versionId, String expression, String languageVersion,
            YflType resultType, Supplier<? extends ReferenceCatalog> catalog) {
        Key key = new Key(tenantId, versionId, languageVersion);
        synchronized (entries) {
            CompiledFormula hit = entries.remove(key);
            if (hit != null) {
                entries.put(key, hit);
                return hit;
            }
        }
        CompileResult r = Yfl.compile(expression, PayrollFunctions.SET, catalog.get(), resultType, languageVersion,
                Limits.DEFAULT);
        if (!r.ok()) {
            throw new IllegalStateException("Formula version " + versionId + " no longer compiles: " + r.errors());
        }
        synchronized (entries) {
            entries.putIfAbsent(key, r.formula());
            return entries.get(key);
        }
    }

    int size() {
        synchronized (entries) {
            return entries.size();
        }
    }
}
