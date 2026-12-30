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
     * CORE-P2-12: the data subject whose key encrypts the P3 custom-field values of a record of a subject-bound
     * target ({@link CustomFieldTarget#subjectType()} set). Default: the record id itself (e.g. {@code hr.person}); a
     * target whose record is not the person (e.g. {@code hr.employment}) returns its person id. Never null for a
     * subject-bound target.
     */
    default UUID subjectId(String table, UUID recordId) {
        return recordId;
    }

    /**
     * @param table          the record table in the module's schema, e.g. {@code person}, {@code assignment}
     * @param viewPermission permission that lets a user read the record (and its custom fields)
     * @param editPermission permission that lets a user change the record (and its custom fields)
     * @param subjectType    CORE-P2-12: set for records tied to one person, to the subject type of the SaaS keyring
     *                       ({@code PERSON}, {@code CANDIDATE}, ... see {@code SubjectKeys}); P3 values are then
     *                       encrypted with that subject's key, so destroying it (DSR erasure) crypto-shreds them.
     *                       {@code null} = an organisation record (unit, location, legal entity): the tenant key.
     */
    record CustomFieldTarget(String table, String labelVi, String labelEn, String viewPermission,
            String editPermission, String subjectType) {

        /** An organisation record (P3 values under the tenant key). */
        public CustomFieldTarget(String table, String labelVi, String labelEn, String viewPermission,
                String editPermission) {
            this(table, labelVi, labelEn, viewPermission, editPermission, null);
        }

        /** A record tied to one person (P3 values under the person's subject key). */
        public static CustomFieldTarget subjectBound(String table, String labelVi, String labelEn,
                String viewPermission, String editPermission, String subjectType) {
            java.util.Objects.requireNonNull(subjectType, "subjectType");
            return new CustomFieldTarget(table, labelVi, labelEn, viewPermission, editPermission, subjectType);
        }

        public boolean isSubjectBound() {
            return subjectType != null;
        }
    }
}
