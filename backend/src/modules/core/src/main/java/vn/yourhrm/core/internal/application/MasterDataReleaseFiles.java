package vn.yourhrm.core.internal.application;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnit;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnitMapping;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Bank;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.BankBranch;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeList;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeValue;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Country;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Currency;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Release;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;

/**
 * Reads a directory of master-data release files (BR-CORE-080/082; review 2026-12-07 X5 / Q7) into a
 * {@link MasterDataReleaseLoader.Release} for {@link MasterDataReleaseLoader#load}, run by the platform release job
 * with the {@code yhrm_platform} role.
 *
 * <p>Files of the directory itself (sub-directories are reference material and never loaded), named
 * {@code <dataset>.<part>.csv} with dataset one of {@link #DATASETS}; columns are the keys of the SaaS release template
 * ({@code MasterDataExcel}) plus {@code status} (DRAFT / APPROVED) and {@code source}, and for code values
 * {@code attr_<key>} columns that become the attributes. Columns NOT NULL in the DDL are required here
 * (e.g. {@code code_value.label_en}, {@code code_list.name_en}). The official commune list is read from
 * {@code gso_commune.<part>.xlsx|csv} by {@link GsoCommuneFile}; it has no status column, so it is APPROVED only when
 * its file name contains {@code .APPROVED.}.
 *
 * <p>{@link #toRelease} refuses a release that has problems, or DRAFT rows unless {@code allowDraft} (dev / test):
 * nothing that legal / the data owner has not signed off is released.
 */
public final class MasterDataReleaseFiles {

    public static final List<String> DATASETS = List.of("country", "currency", "admin_unit", "admin_unit_mapping",
            "bank", "bank_branch", "code_list", "code_value", "gso_commune");
    static final Set<String> LEVELS = Set.of("PROVINCE", "DISTRICT", "COMMUNE");
    static final Set<String> MAPPING_TYPES = Set.of("MERGE", "SPLIT", "RENAME", "RECODE");
    static final Set<String> STATUSES = Set.of("DRAFT", "APPROVED");

    /** What a directory holds: the rows per dataset, the files read, DRAFT row count and the problems found. */
    public record Contents(List<String> files, List<Country> countries, List<Currency> currencies,
            List<AdminUnit> adminUnits, List<AdminUnitMapping> adminUnitMappings, List<Bank> banks,
            List<BankBranch> bankBranches, List<CodeList> codeLists, List<CodeValue> codeValues, int draftRows,
            List<String> problems) {

        /** Item counts per dataset (non-empty only). */
        public Map<String, Integer> counts() {
            Map<String, Integer> m = new LinkedHashMap<>();
            put(m, "COUNTRY", countries.size());
            put(m, "CURRENCY", currencies.size());
            put(m, "ADMIN_UNIT", adminUnits.size());
            put(m, "ADMIN_UNIT_MAPPING", adminUnitMappings.size());
            put(m, "BANK", banks.size());
            put(m, "BANK_BRANCH", bankBranches.size());
            put(m, "CODE_LIST", codeLists.size());
            put(m, "CODE_VALUE", codeValues.size());
            return m;
        }

        private static void put(Map<String, Integer> m, String k, int n) {
            if (n > 0) {
                m.put(k, n);
            }
        }
    }

    private MasterDataReleaseFiles() {
    }

    public static Contents read(Path dir) {
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(Files::isRegularFile).filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Acc acc = new Acc();
        for (Path f : files) {
            String name = f.getFileName().toString();
            String dataset = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
            if (!DATASETS.contains(dataset)) {
                acc.problems.add(name + ": unknown dataset '" + dataset + "' (expected one of " + DATASETS + ")");
                continue;
            }
            acc.files.add(name);
            if ("gso_commune".equals(dataset)) {
                GsoCommuneFile.Result r = GsoCommuneFile.read(f);
                r.problems().forEach(p -> acc.problems.add(name + ": " + p));
                acc.adminUnits.addAll(r.communes());
                if (!name.toUpperCase(Locale.ROOT).contains(".APPROVED.")) {
                    acc.draft += r.communes().size();
                }
                continue;
            }
            ReleaseCsv csv = ReleaseCsv.read(f);
            int line = 0;
            for (Map<String, String> r : csv.rows()) {
                line++;
                String where = name + " row " + line;
                String status = r.get("status");
                if (status == null || !STATUSES.contains(status)) {
                    acc.problems.add(where + ": status must be DRAFT or APPROVED");
                } else if ("DRAFT".equals(status)) {
                    acc.draft++;
                }
                if (r.get("source") == null) {
                    acc.problems.add(where + ": source is required");
                }
                try {
                    acc.add(dataset, r);
                } catch (RuntimeException e) {
                    acc.problems.add(where + ": " + e.getMessage());
                }
            }
        }
        acc.validate();
        return new Contents(List.copyOf(acc.files), List.copyOf(acc.countries), List.copyOf(acc.currencies),
                List.copyOf(acc.adminUnits), List.copyOf(acc.mappings), List.copyOf(acc.banks),
                List.copyOf(acc.branches), List.copyOf(acc.codeLists), List.copyOf(acc.codeValues), acc.draft,
                List.copyOf(acc.problems));
    }

    /** The release to load; refused when the contents have problems, or DRAFT rows without {@code allowDraft}. */
    public static Release toRelease(Contents c, long releaseNo, String title, LocalDate effectiveDate,
            Instant publishedAt, boolean allowDraft) {
        if (!c.problems().isEmpty()) {
            throw new IllegalArgumentException("Release files have " + c.problems().size() + " problems: "
                    + c.problems());
        }
        if (c.draftRows() > 0 && !allowDraft) {
            throw new IllegalStateException(c.draftRows() + " rows are DRAFT (not signed off, X5 / Q7);"
                    + " a draft is never released");
        }
        return new Release(releaseNo, title, effectiveDate, publishedAt, c.countries(), c.currencies(),
                c.adminUnits(), c.adminUnitMappings(), c.banks(), c.bankBranches(), c.codeLists(), c.codeValues());
    }

    private static final class Acc {
        final List<String> files = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        final List<Country> countries = new ArrayList<>();
        final List<Currency> currencies = new ArrayList<>();
        final List<AdminUnit> adminUnits = new ArrayList<>();
        final List<AdminUnitMapping> mappings = new ArrayList<>();
        final List<Bank> banks = new ArrayList<>();
        final List<BankBranch> branches = new ArrayList<>();
        final List<CodeList> codeLists = new ArrayList<>();
        final List<CodeValue> codeValues = new ArrayList<>();
        int draft;

        void add(String dataset, Map<String, String> r) {
            switch (dataset) {
                case "country" -> countries.add(new Country(req(r, "code"), r.get("iso3"), req(r, "name_vi"),
                        req(r, "name_en"), r.get("nationality_vi"), r.get("nationality_en"), bool(r.get("active"))));
                case "currency" -> currencies.add(new Currency(req(r, "code"), req(r, "name_vi"), req(r, "name_en"),
                        Integer.parseInt(req(r, "minor_units"))));
                case "admin_unit" -> adminUnits.add(new AdminUnit(req(r, "code"), upper(req(r, "level")),
                        req(r, "name_vi"), r.get("name_en"), r.get("parent_code"), date(req(r, "valid_from")),
                        date(r.get("valid_to")), r.get("replaced_by_code"), r.get("source_decision")));
                case "admin_unit_mapping" -> mappings.add(new AdminUnitMapping(req(r, "old_code"),
                        req(r, "new_code"), date(req(r, "effective_date")), upper(req(r, "mapping_type")),
                        r.get("share_note")));
                case "bank" -> banks.add(new Bank(req(r, "bank_code"), r.get("bin"), r.get("swift_code"),
                        req(r, "short_name"), req(r, "name_vi"), r.get("name_en"), bool(r.get("active"))));
                case "bank_branch" -> branches.add(new BankBranch(req(r, "bank_code"), req(r, "branch_code"),
                        req(r, "name_vi"), r.get("province_code"), bool(r.get("active"))));
                case "code_list" -> codeLists.add(new CodeList(req(r, "list_code"), req(r, "name_vi"),
                        req(r, "name_en"), bool(r.get("is_tenant_extensible")), bool(r.get("is_statutory")),
                        req(r, "owner_module")));
                case "code_value" -> {
                    Map<String, Object> attrs = new LinkedHashMap<>();
                    r.forEach((k, v) -> {
                        if (k.startsWith("attr_") && v != null) {
                            attrs.put(k.substring(5), v);
                        }
                    });
                    codeValues.add(new CodeValue(req(r, "list_code"), req(r, "value_code"), req(r, "label_vi"),
                            req(r, "label_en"), Integer.parseInt(req(r, "sort_order")), attrs, bool(r.get("active")),
                            date(r.get("valid_from")), date(r.get("valid_to"))));
                }
                default -> throw new IllegalArgumentException("unknown dataset " + dataset);
            }
        }

        void validate() {
            Set<String> seen = new HashSet<>();
            Set<String> unitCodes = new HashSet<>();
            adminUnits.forEach(u -> unitCodes.add(u.code()));
            for (AdminUnit u : adminUnits) {
                if (!seen.add(u.code())) {
                    problems.add("ADMIN_UNIT " + u.code() + ": listed twice");
                }
                if (!LEVELS.contains(u.level())) {
                    problems.add("ADMIN_UNIT " + u.code() + ": level is one of " + LEVELS);
                }
                if (u.parentCode() != null && !unitCodes.contains(u.parentCode())) {
                    problems.add("ADMIN_UNIT " + u.code() + ": parent " + u.parentCode() + " is not in the release");
                }
                if (u.replacedByCode() != null && !unitCodes.contains(u.replacedByCode())) {
                    problems.add("ADMIN_UNIT " + u.code() + ": successor " + u.replacedByCode()
                            + " is not in the release");
                }
                if (u.validTo() != null && !u.validTo().isAfter(u.validFrom())) {
                    problems.add("ADMIN_UNIT " + u.code() + ": valid_to must be after valid_from");
                }
            }
            seen.clear();
            for (AdminUnitMapping m : mappings) {
                String key = m.oldCode() + "->" + m.newCode() + "@" + m.effectiveDate();
                if (!seen.add(key)) {
                    problems.add("ADMIN_UNIT_MAPPING " + key + ": listed twice");
                }
                if (!unitCodes.contains(m.oldCode()) || !unitCodes.contains(m.newCode())) {
                    problems.add("ADMIN_UNIT_MAPPING " + key + ": both units must be in the release");
                }
                if (!MAPPING_TYPES.contains(m.mappingType())) {
                    problems.add("ADMIN_UNIT_MAPPING " + key + ": mapping_type is one of " + MAPPING_TYPES);
                }
            }
            seen.clear();
            Set<String> bins = new HashSet<>();
            for (Bank b : banks) {
                if (!seen.add(b.bankCode())) {
                    problems.add("BANK " + b.bankCode() + ": listed twice");
                }
                if (b.bin() != null && (!b.bin().matches("^[0-9]{6}$") || !bins.add(b.bin()))) {
                    problems.add("BANK " + b.bankCode() + ": BIN " + b.bin() + " is not 6 digits or is used twice");
                }
                if (b.swiftCode() != null && !b.swiftCode().matches("^[A-Z]{4}[A-Z]{2}[A-Z0-9]{2}([A-Z0-9]{3})?$")) {
                    problems.add("BANK " + b.bankCode() + ": SWIFT " + b.swiftCode() + " is not a BIC");
                }
            }
            Set<String> lists = new HashSet<>();
            codeLists.forEach(l -> lists.add(l.listCode()));
            seen.clear();
            for (CodeValue v : codeValues) {
                if (!seen.add(v.listCode() + "/" + v.valueCode())) {
                    problems.add("CODE_VALUE " + v.listCode() + "/" + v.valueCode() + ": listed twice");
                }
                if (!lists.contains(v.listCode())) {
                    problems.add("CODE_VALUE " + v.listCode() + "/" + v.valueCode() + ": list not in the release");
                }
            }
        }

        private static String req(Map<String, String> r, String key) {
            String v = r.get(key);
            if (v == null) {
                throw new IllegalArgumentException(key + " is required");
            }
            return v;
        }

        private static String upper(String s) {
            return s.toUpperCase(Locale.ROOT);
        }

        private static boolean bool(String s) {
            return s == null || "TRUE".equalsIgnoreCase(s) || "1".equals(s) || "X".equalsIgnoreCase(s);
        }

        private static LocalDate date(String s) {
            return s == null ? null : LocalDate.parse(s);
        }
    }
}
