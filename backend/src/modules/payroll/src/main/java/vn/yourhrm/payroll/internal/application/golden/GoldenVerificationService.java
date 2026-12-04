package vn.yourhrm.payroll.internal.application.golden;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollGoldenPack;
import vn.yourhrm.payroll.internal.application.run.RunCalculator;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.golden.GoldenPack;
import vn.yourhrm.payroll.internal.domain.golden.GoldenReport;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Diff;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Outcome;
import vn.yourhrm.payroll.internal.domain.golden.GoldenRunner.Verdict;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.golden.GoldenVerificationStore;
import vn.yourhrm.payroll.internal.infra.golden.GoldenVerificationStore.Row;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link PayrollGoldenPack}: runs the golden pack shipped with this release against a draft legal pack and records
 * the result and the consultant's sign-off (US-PAY-120, P17-02). The calculation is the deterministic kernel; only
 * the storing is I/O.
 */
@Service
public class GoldenVerificationService implements PayrollGoldenPack {

    static final Set<String> DECISIONS = Set.of("APPROVED", "REJECTED");

    private final GoldenVerificationStore store;
    private volatile GoldenPack pack;

    public GoldenVerificationService(GoldenVerificationStore store) {
        this.store = store;
    }

    /** The golden pack of this release (parsed once; immutable resources). */
    GoldenPack pack() {
        GoldenPack p = pack;
        if (p == null) {
            p = GoldenPackLoader.load();
            pack = p;
        }
        return p;
    }

    @Override
    @PayTransactional
    public Verification verifyDraft(long legalPackVersion, DraftValues draft) {
        if (draft == null) {
            throw ApiException.unprocessable("draft-required", "The draft legal values are required");
        }
        GoldenPack p = pack();
        LegalSource source = draft::value;
        GoldenReport report = p.run(GoldenPackLoader.kernelVersion(), source, "v" + legalPackVersion);
        List<Outcome> blocking = report.blocking();
        Map<String, Integer> counts = new LinkedHashMap<>();
        report.counts().forEach((v, n) -> counts.put(v.name(), n));
        List<Map<String, Object>> findings = new ArrayList<>();
        for (Outcome o : report.outcomes()) {
            boolean block = blocking.contains(o);
            if (block || o.verdict() == Verdict.FAIL || o.verdict() == Verdict.AFFECTED
                    || o.verdict() == Verdict.DISPUTED_RAN) {
                findings.add(finding(o, block));
            }
        }
        String text = report.render();
        store.insert(legalPackVersion, p.version(), RunCalculator.CODE_VERSION, !blocking.isEmpty(),
                report.deterministic(), CanonicalJson.write(counts), CanonicalJson.write(findings), text,
                CanonicalJson.sha256Hex(text));
        return store.current(legalPackVersion).map(this::view).orElseThrow();
    }

    @Override
    @PayTransactional
    public Verification signOff(long legalPackVersion, String decision, String consultant, String note) {
        String d = decision == null ? "" : decision.strip().toUpperCase(java.util.Locale.ROOT);
        if (!DECISIONS.contains(d)) {
            throw ApiException.unprocessable("decision-invalid", "The decision is APPROVED or REJECTED");
        }
        if (consultant == null || consultant.isBlank()) {
            throw ApiException.unprocessable("consultant-required", "The consultant who signs off is required");
        }
        if (TenantContext.current().userAccountId() == null) {
            throw ApiException.conflict("signer-required", "A sign-off is recorded for a signed-in user");
        }
        String n = note == null || note.isBlank() ? null : note.strip();
        Row row = store.current(legalPackVersion).orElseThrow(() -> ApiException.notFound("golden verification of"
                + " legal pack version", legalPackVersion));
        if (!row.tenantId().equals(TenantContext.current().tenantId())) {
            throw ApiException.conflict("verification-not-own", "The verification belongs to the platform pack;"
                    + " a tenant signs off only the verifications of its own drafts");
        }
        if (row.decision() != null) {
            throw ApiException.conflict("already-signed-off", "The verification is already signed off ("
                    + row.decision() + "); verify the version again to sign a new result");
        }
        Verification v = view(row);
        if ("APPROVED".equals(d)) {
            if (v.blocking()) {
                throw ApiException.conflict("verification-blocking", "The golden pack does not pass against the"
                        + " draft: a blocking verification cannot be approved");
            }
            if (!v.current()) {
                throw ApiException.conflict("verification-stale", "The verification was run by golden pack "
                        + row.goldenPackVersion() + " / " + row.kernelVersion() + ": verify the version again");
            }
            if (v.counts().getOrDefault(Verdict.AFFECTED.name(), 0) > 0 && n == null) {
                throw ApiException.unprocessable("note-required", "Scenarios are affected by the draft: approving"
                        + " needs a note on how their new values were reviewed");
            }
        }
        if (!store.signOff(row.id(), row.version(), d, consultant.strip(), n)) {
            throw ApiException.conflict("verification-changed", "The verification changed meanwhile; reload it");
        }
        return store.current(legalPackVersion).map(this::view).orElseThrow();
    }

    @Override
    @PayTransactional(readOnly = true)
    public Optional<Verification> latest(long legalPackVersion) {
        return store.current(legalPackVersion).map(this::view);
    }

    @Override
    @PayTransactional(readOnly = true)
    public boolean publishable(long legalPackVersion) {
        return store.current(legalPackVersion).map(this::view).map(Verification::publishable).orElse(false);
    }

    private Verification view(Row r) {
        List<Finding> findings = new ArrayList<>();
        for (Map<String, Object> f : r.findings()) {
            findings.add(new Finding(str(f.get("scenarioId")), str(f.get("area")), str(f.get("title")),
                    str(f.get("verdict")), Boolean.parseBoolean(String.valueOf(f.get("blocking"))), str(f.get("error")),
                    strings(f.get("differences")), strings(f.get("legalChanged"))));
        }
        Signoff s = r.decision() == null ? null
                : new Signoff(r.decision(), r.consultant(), r.note(), r.signedBy(), r.signedAt());
        boolean current = "CURRENT".equals(r.status()) && pack().version().equals(r.goldenPackVersion())
                && RunCalculator.CODE_VERSION.equals(r.kernelVersion());
        return new Verification(r.id(), r.legalPackVersion(), r.goldenPackVersion(), r.kernelVersion(), r.blocking(),
                r.deterministic(), r.counts(), findings, r.reportSha256(), r.report(), r.verifiedBy(), r.verifiedAt(),
                s, current);
    }

    private static Map<String, Object> finding(Outcome o, boolean blocking) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("scenarioId", o.scenario().id());
        f.put("area", o.scenario().area());
        f.put("title", o.scenario().title());
        f.put("verdict", o.verdict().name());
        f.put("blocking", blocking);
        f.put("error", o.error());
        List<String> diffs = new ArrayList<>();
        for (Diff d : o.diffs()) {
            diffs.add(d.field() + ": expected " + d.expected() + ", got " + d.actual());
        }
        f.put("differences", diffs);
        f.put("legalChanged", o.legalChanged());
        return f;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static List<String> strings(Object o) {
        return o instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }
}
