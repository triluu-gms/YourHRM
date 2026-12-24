package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnit;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Bank;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.BankBranch;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeValue;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Country;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Currency;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Release;

/**
 * What a master-data release adds, changes or retires (BR-CORE-087), computed against the global rows before the load
 * in the release transaction. Retired = an admin unit gets an end date or a successor; a country, bank, branch or
 * global code value becomes inactive or (code value) gets an end date.
 */
final class MasterDataReleaseDiff {

    static final String ADDED = "ADDED";
    static final String CHANGED = "CHANGED";
    static final String RETIRED = "RETIRED";

    record Change(String dataset, String itemCode, String changeType, String label, String replacedBy) {
    }

    private MasterDataReleaseDiff() {
    }

    static List<Change> compute(JdbcClient jdbc, Release r) {
        List<Change> out = new ArrayList<>();
        Map<String, Country> countries = existing(jdbc, r.countries().stream().map(Country::code).toList(), """
                select country_code, iso3, name_vi, name_en, nationality_vi, nationality_en, is_active
                  from core.country where country_code in (:c)""",
                rs -> new Country(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getBoolean(7)), Country::code);
        for (Country c : r.countries()) {
            Country old = countries.get(c.code());
            out.add(old == null ? new Change("COUNTRY", c.code(), ADDED, c.nameVi(), null)
                    : old.active() && !c.active() ? new Change("COUNTRY", c.code(), RETIRED, c.nameVi(), null)
                    : old.equals(c) ? null : new Change("COUNTRY", c.code(), CHANGED, c.nameVi(), null));
        }
        Map<String, Currency> currencies = existing(jdbc, r.currencies().stream().map(Currency::code).toList(), """
                select currency_code, name_vi, name_en, minor_units from core.currency where currency_code in (:c)""",
                rs -> new Currency(rs.getString(1).strip(), rs.getString(2), rs.getString(3), rs.getInt(4)),
                Currency::code);
        for (Currency c : r.currencies()) {
            Currency old = currencies.get(c.code());
            out.add(old == null ? new Change("CURRENCY", c.code(), ADDED, c.nameVi(), null)
                    : old.equals(c) ? null : new Change("CURRENCY", c.code(), CHANGED, c.nameVi(), null));
        }
        Map<String, AdminUnit> units = existing(jdbc, r.adminUnits().stream().map(AdminUnit::code).toList(), """
                select admin_unit_code, level, name_vi, name_en, parent_code, valid_from, valid_to, replaced_by_code,
                       source_decision
                  from core.admin_unit where admin_unit_code in (:c)""",
                rs -> new AdminUnit(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class),
                        rs.getString(8), rs.getString(9)), AdminUnit::code);
        for (AdminUnit u : r.adminUnits()) {
            AdminUnit old = units.get(u.code());
            if (old == null) {
                out.add(new Change("ADMIN_UNIT", u.code(), u.validTo() == null && u.replacedByCode() == null ? ADDED
                        : RETIRED, u.nameVi(), u.replacedByCode()));
            } else if ((old.validTo() == null && u.validTo() != null)
                    || (old.replacedByCode() == null && u.replacedByCode() != null)) {
                out.add(new Change("ADMIN_UNIT", u.code(), RETIRED, u.nameVi(), u.replacedByCode()));
            } else if (!Objects.equals(old.nameVi(), u.nameVi()) || !Objects.equals(old.nameEn(), u.nameEn())
                    || !Objects.equals(old.parentCode(), u.parentCode()) || !Objects.equals(old.level(), u.level())
                    || !Objects.equals(old.validFrom(), u.validFrom()) || !Objects.equals(old.validTo(), u.validTo())
                    || !Objects.equals(old.replacedByCode(), u.replacedByCode())) {
                out.add(new Change("ADMIN_UNIT", u.code(), CHANGED, u.nameVi(), u.replacedByCode()));
            }
        }
        Map<String, Bank> banks = existing(jdbc, r.banks().stream().map(Bank::bankCode).toList(), """
                select bank_code, bin, swift_code, short_name, name_vi, name_en, is_active
                  from core.bank where bank_code in (:c)""",
                rs -> new Bank(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getBoolean(7)), Bank::bankCode);
        for (Bank b : r.banks()) {
            Bank old = banks.get(b.bankCode());
            out.add(old == null ? new Change("BANK", b.bankCode(), ADDED, b.shortName(), null)
                    : old.active() && !b.active() ? new Change("BANK", b.bankCode(), RETIRED, b.shortName(), null)
                    : old.equals(b) ? null : new Change("BANK", b.bankCode(), CHANGED, b.shortName(), null));
        }
        Map<String, BankBranch> branches = existing(jdbc,
                r.bankBranches().stream().map(MasterDataReleaseDiff::branchKey).toList(), """
                select bank_code, branch_code, name_vi, province_code, is_active
                  from core.bank_branch where bank_code || '/' || branch_code in (:c)""",
                rs -> new BankBranch(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5)), MasterDataReleaseDiff::branchKey);
        for (BankBranch b : r.bankBranches()) {
            BankBranch old = branches.get(branchKey(b));
            String key = branchKey(b);
            out.add(old == null ? new Change("BANK_BRANCH", key, ADDED, b.nameVi(), null)
                    : old.active() && !b.active() ? new Change("BANK_BRANCH", key, RETIRED, b.nameVi(), null)
                    : old.equals(b) ? null : new Change("BANK_BRANCH", key, CHANGED, b.nameVi(), null));
        }
        record Cv(boolean active, LocalDate validTo, String labelVi, String labelEn, int sort) {
        }
        Map<String, Cv> values = new HashMap<>();
        List<String> valueKeys = r.codeValues().stream().map(v -> v.listCode() + "/" + v.valueCode()).toList();
        if (!valueKeys.isEmpty()) {
            jdbc.sql("""
                    select list_code || '/' || value_code, is_active, valid_to, label_vi, label_en, sort_order
                      from core.code_value
                     where tenant_id = sys.global_tenant_id() and list_code || '/' || value_code in (:c)""")
                    .param("c", valueKeys)
                    .query(rs -> {
                        values.put(rs.getString(1), new Cv(rs.getBoolean(2), rs.getObject(3, LocalDate.class),
                                rs.getString(4), rs.getString(5), rs.getInt(6)));
                    });
        }
        for (CodeValue v : r.codeValues()) {
            String key = v.listCode() + "/" + v.valueCode();
            Cv old = values.get(key);
            if (old == null) {
                out.add(new Change("CODE_VALUE", key, ADDED, v.labelVi(), null));
            } else if ((old.active() && !v.active()) || (old.validTo() == null && v.validTo() != null)) {
                out.add(new Change("CODE_VALUE", key, RETIRED, v.labelVi(), null));
            } else if (old.active() != v.active() || !Objects.equals(old.validTo(), v.validTo())
                    || !Objects.equals(old.labelVi(), v.labelVi()) || !Objects.equals(old.labelEn(), v.labelEn())
                    || old.sort() != v.sortOrder()) {
                out.add(new Change("CODE_VALUE", key, CHANGED, v.labelVi(), null));
            }
        }
        out.removeIf(Objects::isNull);
        return out;
    }

    static void store(JdbcClient jdbc, long releaseNo, List<Change> changes) {
        for (Change c : changes) {
            jdbc.sql("""
                    insert into core.master_data_release_change (release_no, dataset, item_code, change_type, label,
                           replaced_by) values (:n, :ds, :code, :type, :label, :rep)
                    on conflict do nothing""")
                    .param("n", releaseNo).param("ds", c.dataset()).param("code", c.itemCode())
                    .param("type", c.changeType()).param("label", c.label()).param("rep", c.replacedBy()).update();
        }
    }

    private static String branchKey(BankBranch b) {
        return b.bankCode() + "/" + b.branchCode();
    }

    @FunctionalInterface
    private interface Row<T> {
        T map(java.sql.ResultSet rs) throws java.sql.SQLException;
    }

    private static <T> Map<String, T> existing(JdbcClient jdbc, List<String> codes, String sql, Row<T> row,
            Function<T, String> key) {
        Map<String, T> out = new HashMap<>();
        if (codes.isEmpty()) {
            return out;
        }
        for (T t : jdbc.sql(sql).param("c", codes).query((rs, n) -> row.map(rs)).list()) {
            out.put(key.apply(t), t);
        }
        return out;
    }
}
