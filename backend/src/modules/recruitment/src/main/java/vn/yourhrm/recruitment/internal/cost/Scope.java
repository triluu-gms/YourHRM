package vn.yourhrm.recruitment.internal.cost;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import vn.yourhrm.shared.auth.api.ScopePredicate;

/**
 * A Core data scope as an SQL condition on a legal entity and an org unit column (BR-REC-011): tenant-wide, or the
 * row's legal entity / org unit is in scope. Empty sets get a never-matching id so {@code in (...)} stays valid.
 */
record Scope(ScopePredicate predicate) {

    private static final UUID NONE = new UUID(0, 0);

    String sql(String legalEntityColumn, String orgUnitColumn) {
        return "(:scope_tw or " + legalEntityColumn + " in (:scope_les) or " + orgUnitColumn + " in (:scope_ous))";
    }

    StatementSpec bind(StatementSpec spec) {
        return spec.param("scope_tw", predicate.tenantWide())
                .param("scope_les", nonEmpty(predicate.legalEntityIds()))
                .param("scope_ous", nonEmpty(predicate.orgUnitIds()));
    }

    boolean isEmpty() {
        return predicate.isEmpty();
    }

    private static Set<UUID> nonEmpty(Set<UUID> ids) {
        Set<UUID> out = new HashSet<>(ids);
        out.add(NONE);
        return out;
    }
}
