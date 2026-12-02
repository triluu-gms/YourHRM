package vn.yourhrm.payroll.internal.application.formula;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendanceCategories;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.formula.PayrollCatalog;
import vn.yourhrm.payroll.internal.domain.lookup.LookupTableDef;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.expression.YflType;

/**
 * Builds the {@link PayrollCatalog} a formula is checked against when it is saved (US-PAY-003): the tenant's pay
 * components, lookup tables and pay scales (P6-03), the Attendance Result categories T&amp;A can produce, and the legal
 * parameters the pack defines on the date. Call inside a Payroll transaction. Fails closed: without a Legal Parameter
 * Service no {@code PARAM} key exists, without T&amp;A no {@code ATT} category does.
 */
@Service
public class PayrollCatalogService {

    /** Pay scales are read by grade code and step code (P6-03). */
    static final PayrollCatalog.Table PAY_SCALE = new PayrollCatalog.Table(List.of(YflType.TEXT, YflType.TEXT),
            YflType.DECIMAL);

    private final ComponentStore components;
    private final LookupStore lookups;
    private final ObjectProvider<AttendanceCategories> attendance;
    private final ObjectProvider<LegalParameters> legalParameters;

    public PayrollCatalogService(ComponentStore components, LookupStore lookups,
            ObjectProvider<AttendanceCategories> attendance, ObjectProvider<LegalParameters> legalParameters) {
        this.components = components;
        this.lookups = lookups;
        this.attendance = attendance;
        this.legalParameters = legalParameters;
    }

    /** The catalog as of {@code asOf} (legal parameters are read on that date). */
    public PayrollCatalog asOf(LocalDate asOf) {
        Set<String> componentCodes = new HashSet<>();
        components.components(null, null).forEach(c -> componentCodes.add(c.data().code()));
        // the kernel's earnings are computed before any formula (US-PAY-043) and may be read with ELEMENT()
        componentCodes.addAll(List.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY, KernelCodes.OT_PAY,
                KernelCodes.NIGHT_PAY));
        Map<String, PayrollCatalog.Table> tables = new HashMap<>();
        Set<String> bands = new HashSet<>();
        lookups.payScaleCodes().forEach(code -> tables.put(code, PAY_SCALE));
        lookups.tables("ACTIVE").forEach(t -> {
            LookupTableDef d = t.def();
            if (d.kind() == LookupTableDef.Kind.KEYED) {
                tables.put(d.code(), new PayrollCatalog.Table(d.keyTypes(), d.valueType()));
            } else {
                bands.add(d.code());
            }
        });
        return new PayrollCatalog(componentCodes, tables, bands, attendanceCategories(),
                key -> param(key, asOf));
    }

    /** The categories T&amp;A can produce for this tenant (empty without T&amp;A). */
    public SortedSet<String> attendanceCategories() {
        AttendanceCategories a = attendance.getIfAvailable();
        return a == null ? new TreeSet<>() : a.categories();
    }

    private Optional<Object> param(String key, LocalDate asOf) {
        LegalParameters lps = legalParameters.getIfAvailable();
        if (lps == null) {
            return Optional.empty();
        }
        return lps.value(key, LegalParameters.Scope.tenant(), asOf).map(LegalParameters.Value::value);
    }
}
