package vn.yourhrm.payroll.internal.domain.golden;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;

/**
 * The versioned golden pack (US-PAY-115, NFR-PAY-008): the manifest ({@code pack.yaml}), the legal packs the expected
 * values assume and the scenario files it lists. Scenario ids are unique across the pack.
 *
 * @param version the pack version (bumped whenever a scenario or an expected value changes)
 * @param kernel  the kernel version line the pack was written for (informational; each scenario has its range)
 */
public record GoldenPack(String version, String kernel, Map<String, GoldenLegalPack> legalPacks,
        List<GoldenScenario> scenarios) {

    public GoldenPack {
        legalPacks = Map.copyOf(legalPacks);
        scenarios = List.copyOf(scenarios);
    }

    /**
     * Parses a pack.
     *
     * @param manifest the manifest: {@code version}, {@code kernel}, {@code legalPacks: [file]}, {@code files: [file]}
     * @param files    reads a file of the pack (relative path) as plain data
     */
    public static GoldenPack parse(Map<String, Object> manifest, Function<String, Map<String, Object>> files) {
        String version = GoldenData.str(manifest.get("version"));
        if (version == null) {
            throw new GoldenFormatException("pack.yaml has no version");
        }
        Map<String, GoldenLegalPack> packs = new LinkedHashMap<>();
        for (Object f : GoldenData.list(manifest, "legalPacks")) {
            GoldenLegalPack p = GoldenLegalPack.parse(files.apply(GoldenData.str(f)));
            packs.put(p.name(), p);
        }
        String defaultPack = GoldenData.str(manifest.get("defaultLegalPack"));
        List<GoldenScenario> scenarios = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Object f : GoldenData.list(manifest, "files")) {
            String file = GoldenData.str(f);
            for (GoldenScenario s : GoldenScenario.parseFile(file, files.apply(file))) {
                if (!ids.add(s.id())) {
                    throw new GoldenFormatException("duplicate scenario id " + s.id());
                }
                String lp = s.legalPack() == null ? defaultPack : s.legalPack();
                if (lp == null || !packs.containsKey(lp)) {
                    throw new GoldenFormatException(s.id() + ": unknown legal pack " + lp);
                }
                scenarios.add(withPack(s, lp));
            }
        }
        return new GoldenPack(version, GoldenData.str(manifest.get("kernel")), packs, scenarios);
    }

    private static GoldenScenario withPack(GoldenScenario s, String pack) {
        return new GoldenScenario(s.id(), s.file(), s.area(), s.title(), s.target(), s.status(),
                s.consultantSignoff(), s.since(), s.until(), pack, s.legalOverrides(), s.refs(), s.tags(),
                s.derivation(), s.note(), s.input(), s.expect());
    }

    /** Runs every scenario with the legal pack its expected values assume. */
    public GoldenReport run(String kernelVersion) {
        return run(kernelVersion, null, null);
    }

    /**
     * Runs every scenario; with a {@code draft} legal source the calculations read the draft (US-PAY-120).
     *
     * @param draftLabel how the draft is named in the report (e.g. its pack version)
     */
    public GoldenReport run(String kernelVersion, LegalSource draft, String draftLabel) {
        List<GoldenRunner.Outcome> out = new ArrayList<>();
        for (GoldenScenario s : scenarios) {
            out.add(GoldenRunner.run(s, legalPacks.get(s.legalPack()), draft, kernelVersion));
        }
        return new GoldenReport(version, kernelVersion, draftLabel, out);
    }
}
