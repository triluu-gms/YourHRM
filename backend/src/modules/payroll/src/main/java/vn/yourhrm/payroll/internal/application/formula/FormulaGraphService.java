package vn.yourhrm.payroll.internal.application.formula;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.formula.ComponentGraph;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.FormulaUse;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore.VersionRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.expression.Dependency;

/**
 * The component dependency graph of a date window and the cycle check of every save that can change it (BR-PAY-005,
 * US-PAY-005, decision P9-01): tenant-wide, over every ACTIVE component version and every ACTIVE structure line that
 * uses a formula on any day of the window, with every PUBLISHED version of those formulas overlapping it. Conservative
 * by design: an edge that exists on any day of the window counts, so nothing is accepted that some pay group or day
 * would later reject. A cycle refuses the save with 409 {@code formula-cycle} and the path.
 */
@Service
public class FormulaGraphService {

    private final FormulaStore store;

    public FormulaGraphService(FormulaStore store) {
        this.store = store;
    }

    /** What a pending save changes in the graph. */
    public sealed interface Change permits FormulaChange, ComponentChange {
    }

    /** A formula version about to be published: its dependencies replace the formula's in the window. */
    public record FormulaChange(UUID formulaId, List<String> dependencies) implements Change {
    }

    /** A component version about to be activated: the component uses {@code formulaId} in the window. */
    public record ComponentChange(String componentCode, UUID formulaId) implements Change {
    }

    /** The graph of {@code window} as it would be after {@code change} ({@code null}: as it is). */
    public ComponentGraph graph(EffectivePeriod window, Change change) {
        List<FormulaUse> uses = new ArrayList<>(store.formulaUses(window));
        Map<UUID, Set<String>> referenced = new HashMap<>();
        for (VersionRow v : store.publishedOverlapping(window)) {
            referenced.computeIfAbsent(v.formulaId(), k -> new TreeSet<>()).addAll(elements(v.dependencies()));
        }
        if (change instanceof FormulaChange f) {
            referenced.put(f.formulaId(), new TreeSet<>(elements(f.dependencies())));
        } else if (change instanceof ComponentChange c) {
            uses.removeIf(u -> u.componentCode().equals(c.componentCode()) && "COMPONENT".equals(u.via()));
            uses.add(new FormulaUse(c.componentCode(), c.formulaId(), "COMPONENT"));
        }
        ComponentGraph graph = new ComponentGraph();
        for (FormulaUse u : uses) {
            graph.addNode(u.componentCode());
            for (String target : referenced.getOrDefault(u.formulaId(), Set.of())) {
                graph.addEdge(u.componentCode(), target);
            }
        }
        return graph;
    }

    /** Refuses {@code change} when the graph of {@code window} would then have a cycle. */
    public void requireAcyclic(EffectivePeriod window, Change change) {
        graph(window, change).findCycle().ifPresent(path -> {
            throw new ApiException(HttpStatus.CONFLICT, "formula-cycle", "The pay components would depend on"
                    + " each other in a circle between " + window.validFrom()
                    + (window.validTo() == null ? "" : " and " + window.validTo()) + ": " + String.join(" -> ", path)
                    + ". Change one of these formulas so the circle is broken", Map.of("path", path));
        });
    }

    /** The components that use {@code formulaId} on some day of {@code window}, in code order. */
    public List<String> usersOf(UUID formulaId, EffectivePeriod window) {
        return store.formulaUses(window).stream().filter(u -> u.formulaId().equals(formulaId))
                .map(FormulaUse::componentCode).distinct().sorted().toList();
    }

    /** The component codes in {@code ELEMENT:} dependencies. */
    static List<String> elements(List<String> dependencies) {
        return dependencies.stream().map(Dependency::parse).filter(d -> PayrollFunctions.ELEMENT.equals(d.kind()))
                .map(Dependency::code).toList();
    }
}
