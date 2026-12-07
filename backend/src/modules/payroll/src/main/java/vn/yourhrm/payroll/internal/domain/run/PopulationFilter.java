package vn.yourhrm.payroll.internal.domain.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The chosen employees of an off-cycle, bonus or correction run (US-PAY-084, decision P14-01; stored in
 * {@code payroll_run.population_filter}). An employment is in the run when it matches every criterion given: one of
 * the listed employments (picked one by one or imported as a list of employee numbers), one of the org units, one of
 * the worker categories, one of the employee categories. An empty criterion does not restrict; a filter with no
 * criterion at all is no filter.
 */
public record PopulationFilter(List<UUID> employmentIds, List<UUID> orgUnitIds, List<String> workerCategoryCodes,
        List<String> employeeCategoryCodes) {

    public static final PopulationFilter NONE = new PopulationFilter(null, null, null, null);

    public PopulationFilter {
        employmentIds = distinct(employmentIds);
        orgUnitIds = distinct(orgUnitIds);
        workerCategoryCodes = distinctCodes(workerCategoryCodes);
        employeeCategoryCodes = distinctCodes(employeeCategoryCodes);
    }

    /** What the filter needs to know of an employment. */
    public record Facts(UUID employmentId, UUID orgUnitId, String workerCategoryCode, String employeeCategoryCode) {
    }

    public boolean isEmpty() {
        return employmentIds.isEmpty() && orgUnitIds.isEmpty() && workerCategoryCodes.isEmpty()
                && employeeCategoryCodes.isEmpty();
    }

    public boolean matches(Facts f) {
        return (employmentIds.isEmpty() || employmentIds.contains(f.employmentId()))
                && (orgUnitIds.isEmpty() || f.orgUnitId() != null && orgUnitIds.contains(f.orgUnitId()))
                && (workerCategoryCodes.isEmpty() || f.workerCategoryCode() != null
                        && workerCategoryCodes.contains(f.workerCategoryCode().toUpperCase(java.util.Locale.ROOT)))
                && (employeeCategoryCodes.isEmpty() || f.employeeCategoryCode() != null
                        && employeeCategoryCodes.contains(f.employeeCategoryCode().toUpperCase(java.util.Locale.ROOT)));
    }

    /** The stored form ({@code population_filter} jsonb); null for no filter. */
    public Map<String, Object> toMap() {
        if (isEmpty()) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employmentIds", employmentIds.stream().map(UUID::toString).toList());
        m.put("orgUnitIds", orgUnitIds.stream().map(UUID::toString).toList());
        m.put("workerCategoryCodes", workerCategoryCodes);
        m.put("employeeCategoryCodes", employeeCategoryCodes);
        return m;
    }

    public static PopulationFilter fromMap(Map<?, ?> m) {
        if (m == null) {
            return NONE;
        }
        return new PopulationFilter(uuids(m.get("employmentIds")), uuids(m.get("orgUnitIds")),
                strings(m.get("workerCategoryCodes")), strings(m.get("employeeCategoryCodes")));
    }

    private static List<UUID> uuids(Object o) {
        List<UUID> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            l.stream().filter(x -> x != null).forEach(x -> out.add(UUID.fromString(x.toString())));
        }
        return out;
    }

    private static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) {
            l.stream().filter(x -> x != null).forEach(x -> out.add(x.toString()));
        }
        return out;
    }

    private static List<UUID> distinct(List<UUID> in) {
        return in == null ? List.of() : List.copyOf(new LinkedHashSet<>(in.stream().filter(x -> x != null).toList()));
    }

    private static List<String> distinctCodes(List<String> in) {
        if (in == null) {
            return List.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        in.stream().filter(x -> x != null && !x.isBlank())
                .forEach(x -> out.add(x.strip().toUpperCase(java.util.Locale.ROOT)));
        return List.copyOf(out);
    }
}
