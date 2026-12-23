package vn.yourhrm.payroll.internal.domain.siretro;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The D02-LT lines of confirmed retroactive SI adjustments (BR-PAY-048): per employment and cause, the origin months
 * with the same old / new SI salary are merged into one line over consecutive months, with the union of their
 * insurance types (in the order SI, HI, UI, OA_OD). A retro recalculation or manual correction is an adjustment of the
 * past months (change {@code RETRO}, plan {@code DC} by default); a late increase an increase from the origin month
 * (change {@code INCREASE}, plan {@code TM} by default). Plan codes are legal-pack values ({@code VSS.D02_LT.PLAN_CODES}
 * keys {@code RETRO_ADJUST} / {@code LATE_INCREASE}, [verify-legal]). Pure.
 */
public final class RetroDeclarationLines {

    public static final List<String> TYPE_ORDER = List.of("SI", "HI", "UI", "OA_OD");
    public static final Map<String, String> DEFAULT_PLANS = Map.of("RETRO_ADJUST", "DC", "LATE_INCREASE", "TM");

    /** One confirmed adjustment (one type of one origin month). */
    public record Item(UUID employmentId, UUID personId, String cause, LocalDate originMonth, String insuranceType,
            BigDecimal oldBasis, BigDecimal newBasis) {
    }

    /** One declaration line. */
    public record Line(UUID employmentId, UUID personId, String changeType, String planCode, LocalDate fromMonth,
            LocalDate toMonth, BigDecimal oldBasis, BigDecimal newBasis, List<String> insuranceTypes,
            String reasonCode) {
    }

    private RetroDeclarationLines() {
    }

    public static List<Line> lines(List<Item> items, Map<String, String> plans) {
        // employment|cause|old|new -> month -> types
        Map<String, TreeMap<LocalDate, Set<String>>> groups = new TreeMap<>();
        Map<String, Item> first = new java.util.HashMap<>();
        for (Item i : items) {
            String key = i.employmentId() + "|" + kind(i.cause()) + "|" + plain(i.oldBasis()) + "|"
                    + plain(i.newBasis());
            groups.computeIfAbsent(key, k -> new TreeMap<>())
                    .computeIfAbsent(i.originMonth().withDayOfMonth(1), m -> new LinkedHashSet<>())
                    .add(i.insuranceType());
            first.putIfAbsent(key, i);
        }
        List<Line> out = new ArrayList<>();
        for (Map.Entry<String, TreeMap<LocalDate, Set<String>>> g : groups.entrySet()) {
            Item i = first.get(g.getKey());
            boolean increase = "LATE_INCREASE".equals(i.cause());
            String plan = plans.getOrDefault(increase ? "LATE_INCREASE" : "RETRO_ADJUST",
                    DEFAULT_PLANS.get(increase ? "LATE_INCREASE" : "RETRO_ADJUST"));
            LocalDate from = null;
            LocalDate to = null;
            Set<String> types = new LinkedHashSet<>();
            for (Map.Entry<LocalDate, Set<String>> m : g.getValue().entrySet()) {
                if (from != null && !m.getKey().equals(to.plusMonths(1))) {
                    out.add(line(i, increase, plan, from, to, types));
                    from = null;
                    types = new LinkedHashSet<>();
                }
                if (from == null) {
                    from = m.getKey();
                }
                to = m.getKey();
                types.addAll(m.getValue());
            }
            if (from != null) {
                out.add(line(i, increase, plan, from, to, types));
            }
        }
        out.sort(Comparator.comparing((Line l) -> l.employmentId().toString()).thenComparing(Line::fromMonth));
        return out;
    }

    private static Line line(Item i, boolean increase, String plan, LocalDate from, LocalDate to, Set<String> types) {
        List<String> ordered = TYPE_ORDER.stream().filter(types::contains).toList();
        return new Line(i.employmentId(), i.personId(), increase ? "INCREASE" : "RETRO", plan, from, to,
                increase ? null : i.oldBasis(), i.newBasis(), ordered, increase ? "LATE_INCREASE" : "RETRO_ADJUST");
    }

    private static String kind(String cause) {
        return "LATE_INCREASE".equals(cause) ? "INC" : "ADJ";
    }

    private static String plain(BigDecimal v) {
        return v == null ? "-" : Objects.toString(v.stripTrailingZeros().toPlainString());
    }
}
