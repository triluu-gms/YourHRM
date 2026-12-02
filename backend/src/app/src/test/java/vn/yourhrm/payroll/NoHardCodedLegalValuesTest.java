package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * US-PAY-024 / NFR-PAY-007 code scan: payroll code never hard-codes a statutory value (ADR-0010, BR-PAY-010); every
 * rate, cap, deduction and minimum wage is read from the Legal Parameter Service. The scan looks at the numeric
 * literals of the Java code of the payroll module and the formula language (comments and string literals excluded,
 * so documentation may quote example values) and refuses the well-known VN statutory values: SI / HI / UI / KPCĐ
 * rates, the PIT family deductions, the exemption caps, the reference level and the regional minimum wages. The list
 * holds examples, not the law: it is only a tripwire.
 */
class NoHardCodedLegalValuesTest {

    /** Statutory example values [verify-legal]; compared numerically (0.080 = 0.08, 730_000 = 730000). */
    static final Set<BigDecimal> STATUTORY = Stream.of(
            // contribution rates (employee / employer / totals)
            "0.08", "0.015", "0.175", "0.03", "0.105", "0.215", "0.005", "0.003",
            // PIT family deductions (old / new), casual-income threshold
            "11000000", "4400000", "15500000", "6200000", "2000000",
            // exemption caps, reference level, regional minimum wages
            "730000", "5000000", "2340000", "4960000", "4410000", "3860000", "3450000")
            .map(BigDecimal::new).collect(java.util.stream.Collectors.toUnmodifiableSet());

    static final Pattern NUMBER = Pattern.compile("(?<![\\w.])(\\d[\\d_]*(?:\\.\\d+)?)[dDfFlL]?(?![\\w.])");

    static final List<Path> ROOTS = List.of(Paths.get("../modules/payroll/src/main/java"),
            Paths.get("../shared/expression/src/main/java"));

    @Test
    void payrollCodeHasNoStatutoryLiteral() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path root : ROOTS) {
            assertThat(root).as("source root %s", root.toAbsolutePath()).isDirectory();
            try (Stream<Path> files = Files.walk(root)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    for (String literal : statutoryLiterals(Files.readString(f, StandardCharsets.UTF_8))) {
                        found.add(root.relativize(f) + ": " + literal);
                    }
                }
            }
        }
        assertThat(found).as("read statutory values from the Legal Parameter Service (getParam)").isEmpty();
    }

    @Test
    void theScanSeesCodeButNotCommentsOrStrings() {
        String source = """
                /** The meal cap, e.g. 730000. */
                class X {
                    // 0.08 of the salary
                    static final String DOC = "ROUND(BASIC * 0.105, 0)";
                    static final String BLOCK = \"""
                            11000000
                            \""";
                    BigDecimal rate = new BigDecimal("0.08");
                    long cap = 730_000L;
                    BigDecimal r = BigDecimal.valueOf(0.105);
                    int days = 26;
                }
                """;
        assertThat(statutoryLiterals(source)).containsExactly("0.08", "730_000", "0.105");
    }

    static List<String> statutoryLiterals(String source) {
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER.matcher(stripCommentsAndStrings(source));
        while (m.find()) {
            String lit = m.group(1);
            if (STATUTORY.stream().anyMatch(v -> v.compareTo(new BigDecimal(lit.replace("_", ""))) == 0)) {
                out.add(lit);
            }
        }
        return out;
    }

    /** Blanks comments, text blocks and string / char literals, except strings that hold only a number. */
    static String stripCommentsAndStrings(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("/*", i)) {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? s.length() : end + 2;
                out.append(' ');
            } else if (s.startsWith("//", i)) {
                int end = s.indexOf('\n', i);
                i = end < 0 ? s.length() : end;
            } else if (s.startsWith("\"\"\"", i)) {
                int end = s.indexOf("\"\"\"", i + 3);
                i = end < 0 ? s.length() : end + 3;
                out.append("\"\"");
            } else if (s.charAt(i) == '"' || s.charAt(i) == '\'') {
                char q = s.charAt(i);
                int j = i + 1;
                while (j < s.length() && s.charAt(j) != q) {
                    j += s.charAt(j) == '\\' ? 2 : 1;
                }
                String content = s.substring(i + 1, Math.min(j, s.length()));
                i = j + 1;
                // a string holding only a number is code in disguise (new BigDecimal("0.08")): keep it
                out.append(q).append(content.matches("[\\d_.]+") ? " " + content + " " : "").append(q);
            } else {
                out.append(s.charAt(i++));
            }
        }
        return out.toString();
    }
}
