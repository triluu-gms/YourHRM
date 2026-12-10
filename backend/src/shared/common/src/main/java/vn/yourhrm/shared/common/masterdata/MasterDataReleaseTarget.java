package vn.yourhrm.shared.common.masterdata;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * The global master-data store a back-office release is loaded into (BR-SAAS-032, US-SAAS-014/015; BR-CORE-080/087).
 * Core owns the store and implements this; SaaS owns the operator flow (draft, review, publish) and declares it here
 * because it may not depend on Core. A release is loaded all or nothing; Core records it in
 * {@code core.master_data_release} and publishes {@code core.MasterDataReleased}.
 */
public interface MasterDataReleaseTarget {

    /** The highest release number loaded so far (0 when none). */
    long lastReleaseNo();

    /** The stored rows whose keys appear in {@code keys}, for validation and the diff against the current data. */
    Release current(Keys keys);

    /**
     * Loads {@code release} through the platform role's connection ({@code yhrm_platform}: the only role allowed to
     * write the global tables). Loading a release number again with the same content is a no-op; with other content
     * it fails.
     *
     * @return true when it was loaded now, false when it already was
     */
    boolean load(DataSource platformDataSource, Release release);

    /** Keys to look up: country codes, admin-unit codes, bank codes, "bank/branch" pairs. */
    record Keys(Collection<String> countries, Collection<String> adminUnits, Collection<String> banks,
            Collection<String> bankBranches) {
    }

    record Release(long releaseNo, String title, LocalDate effectiveDate, Instant publishedAt, List<Country> countries,
            List<AdminUnit> adminUnits, List<AdminUnitMapping> adminUnitMappings, List<Bank> banks,
            List<BankBranch> bankBranches) {

        public Release {
            countries = countries == null ? List.of() : List.copyOf(countries);
            adminUnits = adminUnits == null ? List.of() : List.copyOf(adminUnits);
            adminUnitMappings = adminUnitMappings == null ? List.of() : List.copyOf(adminUnitMappings);
            banks = banks == null ? List.of() : List.copyOf(banks);
            bankBranches = bankBranches == null ? List.of() : List.copyOf(bankBranches);
        }

        /** Item counts per dataset (only non-empty ones). */
        public Map<String, Integer> counts() {
            Map<String, Integer> out = new LinkedHashMap<>();
            if (!countries.isEmpty()) {
                out.put("COUNTRY", countries.size());
            }
            if (!adminUnits.isEmpty()) {
                out.put("ADMIN_UNIT", adminUnits.size());
            }
            if (!adminUnitMappings.isEmpty()) {
                out.put("ADMIN_UNIT_MAPPING", adminUnitMappings.size());
            }
            if (!banks.isEmpty()) {
                out.put("BANK", banks.size());
            }
            if (!bankBranches.isEmpty()) {
                out.put("BANK_BRANCH", bankBranches.size());
            }
            return out;
        }
    }

    /** A country and its nationality labels. */
    record Country(String code, String iso3, String nameVi, String nameEn, String nationalityVi, String nationalityEn,
            boolean active) {
    }

    /** {@code level}: PROVINCE, DISTRICT or COMMUNE. */
    record AdminUnit(String code, String level, String nameVi, String nameEn, String parentCode, LocalDate validFrom,
            LocalDate validTo, String replacedByCode, String sourceDecision) {
    }

    /** {@code mappingType}: MERGE, SPLIT, RENAME or RECODE. */
    record AdminUnitMapping(String oldCode, String newCode, LocalDate effectiveDate, String mappingType,
            String shareNote) {
    }

    record Bank(String bankCode, String bin, String swiftCode, String shortName, String nameVi, String nameEn,
            boolean active) {
    }

    record BankBranch(String bankCode, String branchCode, String nameVi, String provinceCode, boolean active) {
    }
}
