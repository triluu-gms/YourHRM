package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-110 / NFR-PAY-004 on the DDL of schema {@code pay}: every P3 column (bank account, tax code, SI number,
 * national id, payslip password) is an encrypted {@code bytea *_enc} column, no identifier is stored in clear, and
 * every {@code *_enc} column is classified {@code pii:P3}. Amounts stay P2 plaintext (X-01).
 */
class PayrollPiiColumnsTest {

    static final Path DDL = Paths.get("../../../database/postgresql/ddl/005_pay.sql");
    /** Personal identifiers that must never be a plain column. */
    static final Set<String> PLAIN_FORBIDDEN = Set.of("tax_code", "si_number", "national_id", "account_no",
            "bank_account_no", "id_number", "passport_no", "pdf_password");
    static final Pattern TABLE = Pattern.compile("CREATE TABLE (pay\\.\\w+) \\((.*?)\\n\\)", Pattern.DOTALL);
    static final Pattern COLUMN = Pattern.compile("^\\s{2}(\\w+)\\s+([\\w.()]+(?:\\s*\\(\\d+(?:,\\d+)?\\))?)(.*)$");
    static final Pattern COMMENT_ON = Pattern.compile("COMMENT ON COLUMN (pay\\.\\w+)\\.(\\w+)\\s+IS\\s+'([^']*)'");

    record Column(String table, String name, String type, String inline) {
    }

    static List<Column> columns(String ddl) {
        List<Column> out = new ArrayList<>();
        Matcher t = TABLE.matcher(ddl);
        while (t.find()) {
            for (String line : t.group(2).split("\\n")) {
                Matcher c = COLUMN.matcher(line);
                if (c.matches() && !"CONSTRAINT".equals(c.group(1))) {
                    out.add(new Column(t.group(1), c.group(1), c.group(2), c.group(3)));
                }
            }
        }
        return out;
    }

    @Test
    void p3ColumnsAreEncryptedAndNoIdentifierIsStoredInClear() throws IOException {
        assertThat(DDL).as("DDL %s", DDL.toAbsolutePath()).isRegularFile();
        String ddl = Files.readString(DDL, StandardCharsets.UTF_8);
        Map<String, String> comments = new LinkedHashMap<>();
        Matcher m = COMMENT_ON.matcher(ddl);
        while (m.find()) {
            comments.put(m.group(1) + "." + m.group(2), m.group(3));
        }
        List<Column> cols = columns(ddl);
        assertThat(cols).hasSizeGreaterThan(500);

        List<String> violations = new ArrayList<>();
        for (Column c : cols) {
            String key = c.table() + "." + c.name();
            boolean p3 = c.inline().contains("pii:P3") || comments.getOrDefault(key, "").contains("pii:P3");
            if (p3 && !(c.name().endsWith("_enc") && c.type().startsWith("bytea"))) {
                violations.add(key + " is pii:P3 but not an encrypted bytea *_enc column");
            }
            if (c.name().endsWith("_enc") && !p3) {
                violations.add(key + " is encrypted but not classified pii:P3");
            }
            if (PLAIN_FORBIDDEN.contains(c.name())) {
                violations.add(key + " stores a personal identifier in clear");
            }
        }
        assertThat(violations).isEmpty();
        // the known P3 columns of payroll are all there
        assertThat(cols).extracting(c -> c.table() + "." + c.name()).contains(
                "pay.bank_payment_line.account_no_enc", "pay.casual_payee.tax_code_enc",
                "pay.casual_payee.national_id_enc", "pay.casual_payee.account_no_enc",
                "pay.employee_pay_profile.tax_code_enc", "pay.employee_pay_profile.si_number_enc",
                "pay.payslip_delivery_preference.pdf_password_enc");
    }
}
