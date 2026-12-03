package vn.yourhrm.payroll.internal.domain.golden;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One golden scenario (US-PAY-115, NFR-PAY-008): inputs, the hand-computed expected values and their derivation, the
 * review state. A scenario is data: the consultant reads the file, never the Java.
 *
 * @param id                unique id in the pack (e.g. {@code ERN-012})
 * @param file              the file it comes from (relative to the pack root)
 * @param area              EARNINGS, INSURANCE, PIT, SPECIAL ...
 * @param title             one line
 * @param target            what is calculated: KERNEL (gross-to-net of one employment and period), CASUAL (one casual
 *                          payment) or ANNUAL_PIT (the year-end finalisation of an authorised employee)
 * @param status            ACTIVE (runs, must match), PENDING (not run: the feature is not in the kernel yet; the
 *                          expected values are written), DISPUTED (runs, reported, never fails: the law or the source
 *                          is ambiguous, see {@code note})
 * @param consultantSignoff {@code pending} until a VN payroll consultant validated the scenario (NFR-PAY-008)
 * @param since             first kernel version the scenario applies to (e.g. {@code 1.0})
 * @param until             kernel version from which it no longer applies (exclusive), null = open
 * @param legalPack         name of the legal pack the expected values assume
 * @param legalOverrides    values of this scenario on top of the pack
 * @param refs              BR / US / law references, {@code [verify-legal]} marks
 * @param tags              free tags (GROSS, NET, OT ...)
 * @param derivation        how the expected values were computed by hand
 * @param note              why PENDING or DISPUTED
 * @param input             the input section (format of the target)
 * @param expect            the expected values
 */
public record GoldenScenario(String id, String file, String area, String title, String target, String status,
        String consultantSignoff, String since, String until, String legalPack, Map<String, Object> legalOverrides,
        List<String> refs, List<String> tags, String derivation, String note, Map<String, Object> input,
        Map<String, Object> expect) {

    public static final String ACTIVE = "ACTIVE";
    public static final String PENDING = "PENDING";
    public static final String DISPUTED = "DISPUTED";

    static final Set<String> TARGETS = Set.of("KERNEL", "CASUAL", "ANNUAL_PIT", "RETRO", "SEVERANCE");
    static final Set<String> STATUSES = Set.of(ACTIVE, PENDING, DISPUTED);
    static final Set<String> SIGNOFFS = Set.of("pending", "validated", "rejected");

    public GoldenScenario {
        refs = List.copyOf(refs);
        tags = List.copyOf(tags);
    }

    public boolean verifyLegal() {
        return refs.stream().anyMatch(r -> r.contains("[verify-legal]"));
    }

    /**
     * Reads the scenarios of one file: {@code defaults} (merged into each scenario section by section) and
     * {@code scenarios}.
     */
    static List<GoldenScenario> parseFile(String file, Map<String, Object> doc) {
        String area = GoldenData.str(doc.get("area"));
        Map<String, Object> defaults = GoldenData.map(doc, "defaults");
        List<GoldenScenario> out = new ArrayList<>();
        for (Object o : GoldenData.list(doc, "scenarios")) {
            Map<String, Object> s = GoldenData.merge(defaults, GoldenData.map(o));
            out.add(parse(file, area, s));
        }
        if (out.isEmpty()) {
            throw new GoldenFormatException(file + " has no scenarios");
        }
        return out;
    }

    private static GoldenScenario parse(String file, String area, Map<String, Object> s) {
        String id = GoldenData.str(s.get("id"));
        if (id == null) {
            throw new GoldenFormatException(file + ": a scenario has no id");
        }
        String where = file + " " + id;
        String target = GoldenData.str(s, "target", "KERNEL").toUpperCase();
        if (!TARGETS.contains(target)) {
            throw new GoldenFormatException(where + ": unknown target " + target);
        }
        String status = GoldenData.str(s, "status", "active").toUpperCase();
        if (!STATUSES.contains(status)) {
            throw new GoldenFormatException(where + ": unknown status " + status);
        }
        String signoff = GoldenData.str(s.get("consultant_signoff"));
        if (signoff == null || !SIGNOFFS.contains(signoff)) {
            throw new GoldenFormatException(where + ": consultant_signoff is pending, validated or rejected");
        }
        String note = GoldenData.str(s.get("note"));
        if (!ACTIVE.equals(status) && note == null) {
            throw new GoldenFormatException(where + ": a " + status + " scenario needs a note");
        }
        String derivation = GoldenData.str(s.get("derivation"));
        if (derivation == null) {
            throw new GoldenFormatException(where + ": every scenario shows its hand derivation");
        }
        Map<String, Object> expect = GoldenData.map(s, "expect");
        if (expect.isEmpty()) {
            throw new GoldenFormatException(where + ": no expected values");
        }
        if (("RETRO".equals(target) || "SEVERANCE".equals(target)) && !PENDING.equals(status)) {
            throw new GoldenFormatException(where + ": the kernel has no " + target + " calculation yet; the"
                    + " scenario stays PENDING");
        }
        Set<String> tags = new LinkedHashSet<>();
        GoldenData.list(s, "tags").forEach(t -> tags.add(GoldenData.str(t)));
        List<String> refs = GoldenData.list(s, "refs").stream().map(GoldenData::str).toList();
        return new GoldenScenario(id, file, GoldenData.str(s, "area", area), GoldenData.str(s, "title", id), target,
                status, signoff, GoldenData.str(s, "since", "1.0"), GoldenData.str(s.get("until")),
                GoldenData.str(s, "legalPack", null), GoldenLegalPack.exactValues(GoldenData.map(s, "legal")),
                refs, List.copyOf(tags), derivation, note, GoldenData.map(s, "input"), expect);
    }
}
