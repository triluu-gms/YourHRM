package vn.yourhrm.core.api;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * BR-CORE-087: a module reports which of its current records still use master-data values a release retired, so the
 * tenant's release notice can list them. Called in the tenant's context and transaction (RLS applies); return labels
 * only, never sensitive values (account numbers, ID numbers).
 *
 * <p>Core implements it for locations, legal entities and payer bank accounts.
 * CORE-INTEGRATE: People (addresses on a retired admin unit, employee bank accounts at a retired bank) and Payroll
 * should implement it.
 */
public interface RetiredMasterDataReferences {

    /** Owner module code ({@code core}, {@code hr}, …). */
    String module();

    /**
     * @param retired retired codes per dataset ({@code ADMIN_UNIT}, {@code BANK}, {@code BANK_BRANCH} as
     *                {@code bank/branch}, {@code COUNTRY}, {@code CODE_VALUE} as {@code list/value})
     */
    List<Reference> find(Map<String, Set<String>> retired);

    record Reference(String module, String entity, UUID recordId, String label, String dataset, String code) {
    }
}
