package vn.yourhrm.support;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.people.api.ReorgPackageSource;

/**
 * Dev1 ppl-p2: fake of Core's reorg packages for People (BR-PPL-039) until {@code core.api.ReorgMappings} is integrated
 * (PPL-INTEGRATE). Tests register the employee mappings of a package with {@link #define} and read People's replies
 * with {@link #replies}.
 */
public class TestReorgPackageSource implements ReorgPackageSource {

    /** One {@link #mappingCompleted} call. */
    public record Reply(int moved, List<Failure> failures) {
    }

    private static final Map<UUID, List<EmployeeMapping>> MAPPINGS = new ConcurrentHashMap<>();
    private static final Map<UUID, List<Reply>> REPLIES = new ConcurrentHashMap<>();

    public static void define(UUID packageId, List<EmployeeMapping> mappings) {
        MAPPINGS.put(packageId, List.copyOf(mappings));
    }

    public static List<Reply> replies(UUID packageId) {
        return REPLIES.getOrDefault(packageId, List.of());
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public List<EmployeeMapping> employeeMappings(UUID packageId) {
        return MAPPINGS.getOrDefault(packageId, List.of());
    }

    @Override
    public void mappingCompleted(UUID packageId, int moved, List<Failure> failures) {
        REPLIES.computeIfAbsent(packageId, p -> new java.util.concurrent.CopyOnWriteArrayList<>())
                .add(new Reply(moved, List.copyOf(failures)));
    }
}
