package vn.yourhrm.saas.api;

/**
 * Why a column is left out of the full tenant export by design (SAAS-P2C-01/02): a closed list, so an exclusion cannot
 * stand in for a {@link TenantExportContributor}. An excluded column is listed in the manifest
 * ({@code excludedColumns}) and does not make the export incomplete; it is never written, whatever its type.
 */
public enum TenantExportExclusion {

    /** Every {@code *_bidx} column: HMAC / hash of a value under a platform key, useless to the tenant. The platform
     * excludes it on its own; a module neither declares nor supplies it. */
    BLIND_INDEX,

    /** A secret of the data subject that the tenant (HR) must not see, e.g. the payslip PDF password (R2-17). */
    SUBJECT_SECRET,

    /** Authentication / key material: hash of a link or token secret, signing key, wrapped data key, passphrase,
     * provider credentials. */
    SECURITY_SECRET,

    /** Temporary staging data destroyed after a short time (import rows). */
    TRANSIENT_STAGING
}
