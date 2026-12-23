package vn.yourhrm.core.api;

import java.util.List;
import java.util.UUID;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * The entities of a module that carry tenant-defined custom fields (BR-CORE-086, gap-analysis §5 #11: Core is the
 * single owner of the framework). A module declares a bean; Core stores definitions and values, the module keeps its
 * record and tells Core where the record sits in the organisation for the data-scope check.
 */
public interface CustomFieldTargetCatalogue {

    /** Owner module (core, hr, att, pay, rec) = the target schema. */
    String module();

    List<CustomFieldTarget> targets();

    /**
     * Where the record sits in the organisation (e.g. the employee's org unit), for the scope check of reads and
     * writes. Return {@link AuthorizationTarget#tenant()} when unknown; Core then requires a tenant-wide grant.
     */
    AuthorizationTarget authorizationTarget(String table, UUID recordId);

    /**
     * @param table          the record table in the module's schema, e.g. {@code person}, {@code assignment}
     * @param viewPermission permission that lets a user read the record (and its custom fields)
     * @param editPermission permission that lets a user change the record (and its custom fields)
     */
    record CustomFieldTarget(String table, String labelVi, String labelEn, String viewPermission,
            String editPermission) {
    }
}
