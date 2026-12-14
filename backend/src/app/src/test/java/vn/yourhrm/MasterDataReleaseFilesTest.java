package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.yourhrm.core.internal.application.GsoCommuneFile;
import vn.yourhrm.core.internal.application.MasterDataReleaseFiles;
import vn.yourhrm.core.internal.application.MasterDataReleaseFiles.Contents;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnit;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnitMapping;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Bank;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.CodeValue;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.Release;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;

/**
 * The DRAFT master-data release files in {@code database/postgresql/release-data/core/} (BR-CORE-080/081/082,
 * review 2026-12-07 X5 / Q7): counts, unique codes, every one of the 63 old provinces resolves to one of the 34 new
 * ones, the 54 ethnic groups of QĐ 121-TCTK, banks with unique BINs; DRAFT rows are never released; and the reader of
 * the official GSO commune file (the communes themselves are not shipped).
 */
class MasterDataReleaseFilesTest {

    static final LocalDate MERGER = LocalDate.of(2025, 7, 1);
    static Path dir;
    static Contents contents;

    @BeforeAll
    static void read() {
        dir = Paths.get(System.getProperty("yhrm.release-data.dir", "../../../database/postgresql/release-data"))
                .resolve("core");
        contents = MasterDataReleaseFiles.read(dir);
    }

    @Test
    void filesHaveNoProblemsAndAreAllDraft() {
        assertThat(contents.problems()).isEmpty();
        assertThat(contents.files()).containsExactly("admin_unit.province-2025.DRAFT.csv",
                "admin_unit_mapping.province-2025.DRAFT.csv", "bank.napas-vietqr.DRAFT.csv",
                "code_list.ethnicity.DRAFT.csv", "code_value.ethnicity.DRAFT.csv");
        assertThat(contents.counts()).isEqualTo(Map.of("ADMIN_UNIT", 63, "ADMIN_UNIT_MAPPING", 29, "BANK", 65,
                "CODE_LIST", 1, "CODE_VALUE", 54));
        // every row of every file is DRAFT with a source, and each file says so in its header
        assertThat(contents.draftRows()).isEqualTo(63 + 29 + 65 + 1 + 54);
        for (String f : contents.files()) {
            ReleaseCsv csv = ReleaseCsv.read(dir.resolve(f));
            assertThat(csv.metadata().get("status")).as(f).startsWith("DRAFT");
            assertThat(csv.metadata().get("source")).as(f).isNotBlank();
            assertThat(csv.rows()).as(f).allMatch(r -> "DRAFT".equals(r.get("status")) && r.get("source") != null);
        }
    }

    /** NQ 202/2025/QH15: 34 provinces from 1 July 2025 (28 tỉnh + 6 thành phố), with the codes of QĐ 19/2025. */
    @Test
    void thirtyFourProvincesAfterTheMerger() {
        List<AdminUnit> current = valid(MERGER);
        assertThat(current).hasSize(34).allMatch(u -> "PROVINCE".equals(u.level()));
        assertThat(current).extracting(AdminUnit::code).containsExactlyInAnyOrder("01", "04", "08", "11", "12", "14",
                "15", "19", "20", "22", "24", "25", "31", "33", "37", "38", "40", "42", "44", "46", "48", "51", "52",
                "56", "66", "68", "75", "79", "80", "82", "86", "91", "92", "96");
        assertThat(current).filteredOn(u -> u.nameVi().startsWith("Thành phố")).hasSize(6);
        assertThat(current).filteredOn(u -> u.nameVi().startsWith("Tỉnh")).hasSize(28);
        assertThat(valid(MERGER.minusDays(1))).hasSize(63 - 23);   // the 23 merged units start on 1 July 2025
    }

    /** 63 → 34: every old province is either a current code or mapped (MERGE) to exactly one current province. */
    @Test
    void everyOldProvinceIsMapped() {
        Map<String, AdminUnit> byCode = contents.adminUnits().stream()
                .collect(Collectors.toMap(AdminUnit::code, Function.identity()));
        Set<String> current = valid(MERGER).stream().map(AdminUnit::code).collect(Collectors.toSet());
        ReleaseCsv table = ReleaseCsv.read(dir.resolve("reference/province_63_to_34.DRAFT.csv"));
        assertThat(table.rows()).hasSize(63);
        assertThat(table.rows().stream().map(r -> r.get("old_code")).distinct()).hasSize(63);
        assertThat(table.rows().stream().map(r -> r.get("new_code")).collect(Collectors.toSet())).isEqualTo(current);
        Map<String, Long> kinds = table.rows().stream()
                .collect(Collectors.groupingBy(r -> r.get("change"), Collectors.counting()));
        assertThat(kinds).isEqualTo(Map.of("UNCHANGED", 11L, "MERGED_KEEPS_CODE", 23L, "MERGED_INTO", 29L));

        for (Map<String, String> r : table.rows()) {
            String oldCode = r.get("old_code");
            String newCode = r.get("new_code");
            assertThat(byCode).as(oldCode).containsKey(oldCode);
            if (oldCode.equals(newCode)) {
                assertThat(current).as(oldCode).contains(oldCode);
                continue;
            }
            AdminUnit old = byCode.get(oldCode);
            assertThat(old.validTo()).as(oldCode).isEqualTo(MERGER);
            assertThat(old.replacedByCode()).as(oldCode).isEqualTo(newCode);
            assertThat(contents.adminUnitMappings()).as(oldCode)
                    .filteredOn(m -> m.oldCode().equals(oldCode))
                    .singleElement().satisfies(m -> {
                        assertThat(m.newCode()).isEqualTo(newCode);
                        assertThat(m.mappingType()).isEqualTo("MERGE");
                        assertThat(m.effectiveDate()).isEqualTo(MERGER);
                    });
        }
        assertThat(contents.adminUnitMappings()).extracting(AdminUnitMapping::newCode).allMatch(current::contains);
        // spot checks against NQ 202/2025/QH15 Điều 1
        assertThat(target("02")).isEqualTo("08");   // Hà Giang → Tuyên Quang
        assertThat(target("27")).isEqualTo("24");   // Bắc Ninh (cũ) → Bắc Ninh (mã Bắc Giang)
        assertThat(target("74")).isEqualTo("79");   // Bình Dương → TP Hồ Chí Minh
        assertThat(target("89")).isEqualTo("91");   // An Giang (cũ) → An Giang (mã Kiên Giang)
        assertThat(target("93")).isEqualTo("92");   // Hậu Giang → Cần Thơ
    }

    /** QĐ 121-TCTK/PPCĐ (1979): 54 ethnic groups, codes 01–54, Kinh = 01. */
    @Test
    void fiftyFourEthnicGroups() {
        List<CodeValue> eth = contents.codeValues();
        assertThat(eth).hasSize(54).allMatch(v -> "ETHNICITY".equals(v.listCode()));
        assertThat(eth).extracting(CodeValue::valueCode).doesNotHaveDuplicates()
                .allMatch(c -> c.matches("^[0-9]{2}$"));
        assertThat(eth.stream().map(CodeValue::valueCode).mapToInt(Integer::parseInt).sorted().toArray())
                .containsExactly(java.util.stream.IntStream.rangeClosed(1, 54).toArray());
        assertThat(eth).extracting(CodeValue::labelVi).doesNotHaveDuplicates();
        assertThat(eth.getFirst()).satisfies(v -> {
            assertThat(v.valueCode()).isEqualTo("01");
            assertThat(v.labelVi()).isEqualTo("Kinh");
            assertThat(v.attributes()).containsEntry("gso_code", "01");
        });
        // label_en is NOT NULL in core.code_value: documented fallback = the Vietnamese name without diacritics
        assertThat(eth).allMatch(v -> v.labelEn() != null && v.labelEn().matches("^[A-Za-z .-]+$"));
        assertThat(eth.get(1).labelEn()).isEqualTo("Tay");
        assertThat(eth.getLast().labelVi()).isEqualTo("Rơ-măm");
        assertThat(contents.codeLists()).singleElement()
                .satisfies(l -> assertThat(l.statutory()).isTrue());
    }

    @Test
    void banksHaveUniqueCodesAndNapasBins() {
        List<Bank> banks = contents.banks();
        assertThat(banks).hasSize(65);
        assertThat(banks).extracting(Bank::bankCode).doesNotHaveDuplicates();
        assertThat(banks).extracting(Bank::bin).doesNotHaveDuplicates().allMatch(b -> b.matches("^[0-9]{6}$"));
        Map<String, String> bin = banks.stream().collect(Collectors.toMap(Bank::bankCode, Bank::bin));
        assertThat(bin).containsEntry("VCB", "970436").containsEntry("BIDV", "970418")
                .containsEntry("ICB", "970415").containsEntry("VBA", "970405").containsEntry("TCB", "970407");
        // no e-wallet / finance company in the payroll bank list
        assertThat(banks).extracting(Bank::bankCode).doesNotContain("momo", "ZALOPAY", "VTLMONEY", "MAFC", "CAKE");
    }

    /** X5 / Q7: a DRAFT release is refused unless explicitly allowed (dev / test). */
    @Test
    void draftIsNeverReleased() {
        assertThatThrownBy(() -> MasterDataReleaseFiles.toRelease(contents, 1, "test", MERGER, Instant.now(), false))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DRAFT");
        Release r = MasterDataReleaseFiles.toRelease(contents, 1, "test", MERGER, Instant.now(), true);
        assertThat(r.adminUnits()).hasSize(63);
        assertThat(r.codeValues()).hasSize(54);
    }

    /** The official commune file (GSO export) is read, validated and placed under the release's provinces. */
    @Test
    void officialCommuneFileIsAcceptedWithoutShippingIt(@TempDir Path tmp) throws IOException {
        for (String f : contents.files()) {
            Files.copy(dir.resolve(f), tmp.resolve(f));
        }
        // a 3-row stand-in in the GSO export layout (title row, header, codes stored as numbers) - NOT real data
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Sheet1");
            row(s, 0, "DANH MỤC ĐƠN VỊ HÀNH CHÍNH (fixture)");
            row(s, 1, "Mã", "Tên", "Cấp", "Mã TP", "Tỉnh / Thành Phố");
            row(s, 2, "90001", "Thử Một", "Phường", "01", "Thành phố Hà Nội");
            row(s, 3, "90002", "Xã Thử Hai", "Xã", "79", "Thành phố Hồ Chí Minh");
            Row r = s.createRow(4);
            r.createCell(0).setCellValue(90003);
            r.createCell(1).setCellValue("Thử Ba");
            r.createCell(2).setCellValue("Đặc khu");
            r.createCell(3).setCellValue(48);
            wb.write(out);
            Files.write(tmp.resolve("gso_commune.fixture.xlsx"), out.toByteArray());
        }
        Contents c = MasterDataReleaseFiles.read(tmp);
        assertThat(c.problems()).isEmpty();
        List<AdminUnit> communes = c.adminUnits().stream().filter(u -> "COMMUNE".equals(u.level())).toList();
        assertThat(communes).extracting(AdminUnit::code, AdminUnit::nameVi, AdminUnit::parentCode).containsExactly(
                org.assertj.core.groups.Tuple.tuple("90001", "Phường Thử Một", "01"),
                org.assertj.core.groups.Tuple.tuple("90002", "Xã Thử Hai", "79"),
                org.assertj.core.groups.Tuple.tuple("90003", "Đặc khu Thử Ba", "48"));
        assertThat(communes).allMatch(u -> GsoCommuneFile.VALID_FROM.equals(u.validFrom())
                && GsoCommuneFile.SOURCE_DECISION.equals(u.sourceDecision()));
        assertThat(c.draftRows()).isEqualTo(contents.draftRows() + 3);   // no .APPROVED. in the file name

        // a commune under an unknown province, a duplicate and a bad code are reported
        Files.delete(tmp.resolve("gso_commune.fixture.xlsx"));
        Files.writeString(tmp.resolve("gso_commune.bad.csv"), """
                Mã TP,Mã,Tên
                99,90001,Xã A
                01,90001,Xã B
                01,9001X,Xã C
                01,90002,Xã B
                """, StandardCharsets.UTF_8);
        Contents bad = MasterDataReleaseFiles.read(tmp);
        assertThat(bad.problems()).anyMatch(p -> p.contains("parent 99"))
                .anyMatch(p -> p.contains("already on row"))
                .anyMatch(p -> p.contains("not 5 digits"));
    }

    @Test
    void unknownFilesAreReported(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("provinces.csv"), "code\n01\n");
        assertThat(MasterDataReleaseFiles.read(tmp).problems()).singleElement()
                .asString().contains("unknown dataset");
    }

    private static void row(Sheet s, int i, String... values) {
        Row r = s.createRow(i);
        for (int c = 0; c < values.length; c++) {
            r.createCell(c).setCellValue(values[c]);
        }
    }

    private static String target(String oldCode) {
        return contents.adminUnitMappings().stream().filter(m -> m.oldCode().equals(oldCode))
                .map(AdminUnitMapping::newCode).findFirst().orElseThrow();
    }

    private static List<AdminUnit> valid(LocalDate d) {
        return contents.adminUnits().stream().filter(u -> !u.validFrom().isAfter(d)
                && (u.validTo() == null || u.validTo().isAfter(d))).toList();
    }
}
