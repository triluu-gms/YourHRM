package vn.yourhrm.payroll.internal.domain.run;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Chunks of a run's population (ADR-0009 §3, US-PAY-030): about {@value #DEFAULT_SIZE} employments each, grouped by
 * person so that concurrent employments of one person are always calculated in the same chunk (their PIT family
 * deduction and insurance rules look across employments). Deterministic: persons by id, employments by id.
 */
public final class RunChunks {

    public static final int DEFAULT_SIZE = 250;

    /** One employment of the population. */
    public record Member(UUID employmentId, UUID personId) {
    }

    private RunChunks() {
    }

    /** Chunks numbered from 1 in list order; a person's employments are never split, a chunk may exceed size. */
    public static List<List<Member>> split(List<Member> population, int size) {
        if (size < 1) {
            throw new IllegalArgumentException("chunk size must be positive");
        }
        List<Member> sorted = new ArrayList<>(population);
        sorted.sort(Comparator.comparing(Member::personId).thenComparing(Member::employmentId));
        List<List<Member>> out = new ArrayList<>();
        List<Member> current = new ArrayList<>();
        UUID person = null;
        for (Member m : sorted) {
            boolean samePerson = m.personId().equals(person);
            if (!samePerson && current.size() >= size) {
                out.add(List.copyOf(current));
                current = new ArrayList<>();
            }
            current.add(m);
            person = m.personId();
        }
        if (!current.isEmpty()) {
            out.add(List.copyOf(current));
        }
        return out;
    }
}
