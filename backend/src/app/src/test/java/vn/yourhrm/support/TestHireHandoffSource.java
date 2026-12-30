package vn.yourhrm.support;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import vn.yourhrm.people.api.HireHandoffSource;

/**
 * P2C round 2 (PPL-P2C-11/13): People's hand-off port in tests. A package stubbed for a hire id is returned as is
 * (People-side tests of the Bank group without a full Recruitment hiring); any other hire id goes to Recruitment's
 * real adapter ({@code PeopleHireHandoffSource}).
 */
public class TestHireHandoffSource implements HireHandoffSource {

    private final Map<UUID, Package> stubs = new ConcurrentHashMap<>();
    private final ObjectProvider<HireHandoffSource> all;

    public TestHireHandoffSource(ObjectProvider<HireHandoffSource> all) {
        this.all = all;
    }

    public void stub(Package p) {
        stubs.put(p.hireId(), p);
    }

    @Override
    public Optional<Package> pull(UUID hireId) {
        Package p = stubs.get(hireId);
        if (p != null) {
            return Optional.of(p);
        }
        return all.orderedStream().filter(s -> s != this).findFirst().flatMap(s -> s.pull(hireId));
    }
}
