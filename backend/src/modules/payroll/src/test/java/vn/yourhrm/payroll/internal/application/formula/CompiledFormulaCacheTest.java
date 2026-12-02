package vn.yourhrm.payroll.internal.application.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.expression.CompiledFormula;
import vn.yourhrm.shared.expression.ReferenceCatalog;
import vn.yourhrm.shared.expression.YflType;

/** US-PAY-006: a version is compiled once per tenant and language version; tenants never share compiled trees. */
class CompiledFormulaCacheTest {

    static final ReferenceCatalog CATALOG = (kind, code) -> "BASIC".equals(code) ? Optional.of(YflType.DECIMAL)
            : Optional.empty();

    @Test
    void compilesOncePerTenantVersionAndLanguageVersion() {
        CompiledFormulaCache cache = new CompiledFormulaCache();
        AtomicInteger catalogReads = new AtomicInteger();
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        var supplier = (java.util.function.Supplier<ReferenceCatalog>) () -> {
            catalogReads.incrementAndGet();
            return CATALOG;
        };
        CompiledFormula a1 = cache.get(tenantA, version, "BASIC * 2", "1.0", YflType.DECIMAL, supplier);
        CompiledFormula a2 = cache.get(tenantA, version, "BASIC * 2", "1.0", YflType.DECIMAL, supplier);
        CompiledFormula b = cache.get(tenantB, version, "BASIC * 2", "1.0", YflType.DECIMAL, supplier);
        assertThat(a2).isSameAs(a1);
        assertThat(b).isNotSameAs(a1);
        assertThat(catalogReads).hasValue(2);
        assertThat(cache.size()).isEqualTo(2);
    }

    @Test
    void aVersionThatNoLongerCompilesIsAnError() {
        CompiledFormulaCache cache = new CompiledFormulaCache();
        assertThatThrownBy(() -> cache.get(UUID.randomUUID(), UUID.randomUUID(), "BONUS * 2", "1.0",
                YflType.DECIMAL, () -> CATALOG)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("YFL-REF-002");
    }
}
