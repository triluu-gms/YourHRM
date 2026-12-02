package vn.yourhrm.payroll.internal.domain.formula;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The dependency graph of pay components (BR-PAY-005, US-PAY-005): an edge {@code A -> B} when a formula that
 * component A uses references component B ({@code ELEMENT("B")} or the bare code). Pure and deterministic: nodes and
 * edges are visited in code order, so the same graph always gives the same cycle and the same order.
 *
 * <p>{@link #findCycle()} returns the first cycle as a path ({@code [GROSS, OT_PAY, HOURLY_RATE, GROSS]}), so a save
 * can be refused with it. {@link #order(Set)} is the evaluation order of a set of components: dependencies first,
 * ties broken by {@code calcOrder} and then code.
 */
public final class ComponentGraph {

    private final Map<String, Set<String>> edges = new TreeMap<>();

    public ComponentGraph addNode(String component) {
        edges.computeIfAbsent(component, k -> new TreeSet<>());
        return this;
    }

    public ComponentGraph addEdge(String from, String to) {
        addNode(from);
        addNode(to);
        edges.get(from).add(to);
        return this;
    }

    /** Removes the outgoing edges of {@code component} (its formula is being replaced). */
    public ComponentGraph clearEdges(String component) {
        addNode(component);
        edges.get(component).clear();
        return this;
    }

    public Set<String> dependenciesOf(String component) {
        return Collections.unmodifiableSet(edges.getOrDefault(component, Set.of()));
    }

    /** The components that reference {@code component} directly, in code order. */
    public Set<String> directDependentsOf(String component) {
        Set<String> out = new TreeSet<>();
        edges.forEach((from, to) -> {
            if (to.contains(component) && !from.equals(component)) {
                out.add(from);
            }
        });
        return out;
    }

    /** Every component that depends on {@code component}, directly or through others, in code order. */
    public Set<String> dependentsOf(String component) {
        Set<String> out = new TreeSet<>();
        Deque<String> todo = new ArrayDeque<>(List.of(component));
        while (!todo.isEmpty()) {
            String target = todo.pop();
            edges.forEach((from, to) -> {
                if (to.contains(target) && out.add(from)) {
                    todo.push(from);
                }
            });
        }
        out.remove(component);
        return out;
    }

    /** Every component {@code component} depends on, directly or through others, in code order. */
    public Set<String> transitiveDependenciesOf(String component) {
        Set<String> out = new TreeSet<>();
        Deque<String> todo = new ArrayDeque<>(dependenciesOf(component));
        while (!todo.isEmpty()) {
            String next = todo.pop();
            if (out.add(next)) {
                todo.addAll(dependenciesOf(next));
            }
        }
        return out;
    }

    /** The first cycle in code order, as a closed path; empty when the graph is acyclic. Iterative DFS. */
    public Optional<List<String>> findCycle() {
        Map<String, Integer> state = new HashMap<>();   // absent: new, 1: on the path, 2: done
        for (String root : edges.keySet()) {
            if (state.containsKey(root)) {
                continue;
            }
            Deque<String> path = new ArrayDeque<>();
            Deque<java.util.Iterator<String>> iterators = new ArrayDeque<>();
            path.push(root);
            iterators.push(edges.get(root).iterator());
            state.put(root, 1);
            while (!path.isEmpty()) {
                java.util.Iterator<String> it = iterators.peek();
                if (it.hasNext()) {
                    String next = it.next();
                    Integer s = state.get(next);
                    if (s == null) {
                        state.put(next, 1);
                        path.push(next);
                        iterators.push(edges.getOrDefault(next, Set.of()).iterator());
                    } else if (s == 1) {
                        List<String> cycle = new ArrayList<>();
                        List<String> onPath = new ArrayList<>(path);
                        Collections.reverse(onPath);
                        cycle.addAll(onPath.subList(onPath.indexOf(next), onPath.size()));
                        cycle.add(next);
                        return Optional.of(cycle);
                    }
                } else {
                    state.put(path.pop(), 2);
                    iterators.pop();
                }
            }
        }
        return Optional.empty();
    }

    /**
     * The evaluation order of {@code components} (Kahn's algorithm): each after the components it depends on;
     * among those ready at the same time, lower {@code calcOrder} first, then code. Dependencies outside
     * {@code components} are ignored (they are not in the employee's structure: 0). Throws on a cycle, which a save
     * never lets through.
     */
    public List<String> order(Set<String> components, Map<String, Integer> calcOrder) {
        Map<String, Integer> pending = new HashMap<>();
        for (String c : components) {
            int n = 0;
            for (String d : dependenciesOf(c)) {
                if (components.contains(d) && !d.equals(c)) {
                    n++;
                }
            }
            pending.put(c, n);
        }
        java.util.Comparator<String> byOrder = java.util.Comparator
                .comparing((String c) -> calcOrder.getOrDefault(c, 0)).thenComparing(c -> c);
        java.util.PriorityQueue<String> ready = new java.util.PriorityQueue<>(byOrder);
        pending.forEach((c, n) -> {
            if (n == 0) {
                ready.add(c);
            }
        });
        List<String> out = new ArrayList<>();
        while (!ready.isEmpty()) {
            String c = ready.poll();
            out.add(c);
            for (String other : components) {
                if (!other.equals(c) && dependenciesOf(other).contains(c)) {
                    int n = pending.merge(other, -1, Integer::sum);
                    if (n == 0) {
                        ready.add(other);
                    }
                }
            }
        }
        if (out.size() != components.size()) {
            throw new IllegalStateException("cycle among " + components);
        }
        return out;
    }
}
