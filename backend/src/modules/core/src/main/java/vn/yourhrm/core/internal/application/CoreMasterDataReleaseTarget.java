package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget;

/**
 * Core's global master-data store as the target of the SaaS back-office release flow (BR-SAAS-032, BR-CORE-080/087):
 * reads the current rows for the diff and loads a published release through {@link MasterDataReleaseLoader}.
 * The global tables have no RLS; the application role reads them, only the platform role writes them.
 */
@Component
class CoreMasterDataReleaseTarget implements MasterDataReleaseTarget {

    private final MasterDataReleaseLoader loader;
    private final JdbcClient jdbc;

    CoreMasterDataReleaseTarget(MasterDataReleaseLoader loader, JdbcClient jdbc) {
        this.loader = loader;
        this.jdbc = jdbc;
    }

    @Override
    public long lastReleaseNo() {
        Long n = jdbc.sql("select coalesce(max(release_no), 0) from core.master_data_release").query(Long.class).single();
        return n == null ? 0 : n;
    }

    @Override
    public Release current(Keys k) {
        List<Country> countries = empty(k.countries()) ? List.of() : jdbc.sql("""
                        select country_code, iso3, name_vi, name_en, nationality_vi, nationality_en, is_active
                          from core.country where country_code in (:c)""")
                .param("c", List.copyOf(k.countries()))
                .query((rs, n) -> new Country(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getBoolean(7)))
                .list();
        List<AdminUnit> units = empty(k.adminUnits()) ? List.of() : jdbc.sql("""
                        select admin_unit_code, level, name_vi, name_en, parent_code, valid_from, valid_to,
                               replaced_by_code, source_decision
                          from core.admin_unit where admin_unit_code in (:c)""")
                .param("c", List.copyOf(k.adminUnits()))
                .query((rs, n) -> new AdminUnit(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getObject(6, LocalDate.class),
                        rs.getObject(7, LocalDate.class), rs.getString(8), rs.getString(9)))
                .list();
        List<AdminUnitMapping> mappings = empty(k.adminUnits()) ? List.of() : jdbc.sql("""
                        select old_code, new_code, effective_date, mapping_type, share_note
                          from core.admin_unit_mapping where old_code in (:c)""")
                .param("c", List.copyOf(k.adminUnits()))
                .query((rs, n) -> new AdminUnitMapping(rs.getString(1), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5)))
                .list();
        List<Bank> banks = empty(k.banks()) ? List.of() : jdbc.sql("""
                        select bank_code, bin, swift_code, short_name, name_vi, name_en, is_active
                          from core.bank where bank_code in (:c)""")
                .param("c", List.copyOf(k.banks()))
                .query((rs, n) -> new Bank(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getBoolean(7)))
                .list();
        List<BankBranch> branches = empty(k.bankBranches()) ? List.of() : jdbc.sql("""
                        select bank_code, branch_code, name_vi, province_code, is_active
                          from core.bank_branch where bank_code || '/' || branch_code in (:c)""")
                .param("c", List.copyOf(k.bankBranches()))
                .query((rs, n) -> new BankBranch(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5)))
                .list();
        return new Release(0, null, null, null, countries, units, mappings, banks, branches);
    }

    @Override
    public boolean load(DataSource platformDataSource, Release r) {
        MasterDataReleaseLoader.Release release = new MasterDataReleaseLoader.Release(r.releaseNo(), r.title(),
                r.effectiveDate(), r.publishedAt(),
                r.countries().stream().map(c -> new MasterDataReleaseLoader.Country(c.code(), c.iso3(), c.nameVi(),
                        c.nameEn(), c.nationalityVi(), c.nationalityEn(), c.active())).toList(),
                List.of(),
                r.adminUnits().stream().map(u -> new MasterDataReleaseLoader.AdminUnit(u.code(), u.level(),
                        u.nameVi(), u.nameEn(), u.parentCode(), u.validFrom(), u.validTo(), u.replacedByCode(),
                        u.sourceDecision())).toList(),
                r.adminUnitMappings().stream().map(m -> new MasterDataReleaseLoader.AdminUnitMapping(m.oldCode(),
                        m.newCode(), m.effectiveDate(), m.mappingType(), m.shareNote())).toList(),
                r.banks().stream().map(b -> new MasterDataReleaseLoader.Bank(b.bankCode(), b.bin(), b.swiftCode(),
                        b.shortName(), b.nameVi(), b.nameEn(), b.active())).toList(),
                r.bankBranches().stream().map(b -> new MasterDataReleaseLoader.BankBranch(b.bankCode(),
                        b.branchCode(), b.nameVi(), b.provinceCode(), b.active())).toList(),
                List.of(), List.of());
        return loader.load(platformDataSource, release) == MasterDataReleaseLoader.Outcome.LOADED;
    }

    private static boolean empty(Collection<String> c) {
        return c == null || c.isEmpty();
    }

}
