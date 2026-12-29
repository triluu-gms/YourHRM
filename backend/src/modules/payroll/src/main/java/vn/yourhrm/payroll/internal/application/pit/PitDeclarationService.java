package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Kk;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Line;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pitretro.PitRetroStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * 05/KK-TNCN returns of a legal entity (BR-PAY-056, US-PAY-078): monthly or quarterly per the PIT filing frequency of
 * the legal entity in Core in force at the start of the period, under its tax code and managing tax authority. The
 * figures come from the PIT ledger of the period's tax months: employees' withholding of frozen runs (SUBMITTED or
 * later) and the APPROVED / PAID casual payments (10% residents, 20% non-residents), see {@link Pit05Kk}.
 *
 * <p>A GENERATED return is regenerated in place; once exported (or submitted) a regeneration starts a supplementary
 * return ({@code supplement_seq} + 1, {@code loaiTKhai = B}) holding the full corrected figures. The XML is built on
 * export, validated against the form schema and hashed; it carries no personal data. Legal pack values
 * ({@code [verify-legal]}): {@code PIT.FORM_VERSION} {@code {"05_KK": "<version>" | {"version", "formId"}}} (required),
 * {@code PIT.05_KK.INDICATORS} (indicator name to form code, default {@link Pit05Kk#DEFAULT_CODES}),
 * {@code PIT.05_KK.XSD} (schema text, default the bundled one). Needs {@code pay.pit.declaration} on the legal entity.
 *
 * <p>BR-PAY-064 (decision PAY-P2-18): retro pay a legal entity taxes in its origin month ({@code pay.pit_retro_recalc}
 * of frozen paying runs) counts in the origin period's return; the approval of the paying run brings a filed return of
 * that period up to date with a supplementary DRAFT ({@link #retroSupplement}), exported and submitted as any other.
 */
@Service
public class PitDeclarationService {

    public static final String FORM = "05_KK";
    static final String FORM_VERSION_KEY = "PIT.FORM_VERSION";
    static final String INDICATORS_KEY = "PIT.05_KK.INDICATORS";
    static final String XSD_KEY = "PIT.05_KK.XSD";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    public record IndicatorView(String name, String code, BigDecimal value) {
    }

    public record DeclarationView(UUID id, UUID legalEntityId, String leTaxCode, String taxAuthorityCode,
            String formCode, String formVersion, String periodType, LocalDate periodStart, LocalDate periodEnd,
            boolean supplementary, int supplementSeq, String status, Integer headcount, BigDecimal taxableTotal,
            BigDecimal pitTotal, String xmlSha256, Instant exportedAt, String submissionRef,
            List<IndicatorView> indicators, List<String> notes, int version, String triggerSource, UUID triggerRunId,
            RetroSummary retro) {
    }

    /**
     * BR-PAY-064 / PAY-P2-18: the origin-month PIT recalculations of retro pay counted in the period (frozen paying
     * runs); the per-employee listing is {@code GET /payroll/pit/retro/recalculations} of the period.
     */
    public record RetroSummary(int count, BigDecimal taxableDelta, BigDecimal taxDelta) {
    }

    public record Export(String fileName, byte[] xml) {
    }

    private final PitDeclarationStore store;
    private final PitStore pit;
    private final CasualStore casual;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<LegalEntityProfiles> profiles;

    private final TemplateSchemas schemas;
    private final PitRetroStore retro;

    PitDeclarationService(PitDeclarationStore store, PitStore pit, CasualStore casual, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, ObjectProvider<LegalEntityProfiles> profiles,
            TemplateSchemas schemas, PitRetroStore retro) {
        this.schemas = schemas;
        this.retro = retro;
        this.store = store;
        this.pit = pit;
        this.casual = casual;
        this.authz = authz;
        this.legal = legal;
        this.profiles = profiles;
    }

    /** Generates the return of the period holding {@code month} (the quarter's when the legal entity files quarterly). */
    @PayTransactional
    public DeclarationView generate(UUID legalEntityId, LocalDate month) {
        scope(legalEntityId);
        if (month == null) {
            throw ApiException.unprocessable("period-required", "The period (a month of it) is required");
        }
        Built b = build(legalEntityId, month, null);
        return view(store.find(b.id(), false).orElseThrow(), b.notes());
    }

    /**
     * BR-PAY-064, decision PAY-P2-18: after a paying run whose retro pay was taxed in {@code originMonth} is approved,
     * the return of that period is brought up to date. A return already filed (exported or later) gets a supplementary
     * return in status DRAFT (full corrected figures, as a Phase 1 supplementary) for C&amp;B to review and file; a
     * GENERATED or DRAFT one is regenerated in place; nothing exists yet: nothing to do (the return counts the retro
     * when generated). System call of the run approval (no permission check); never fails the approval: missing Core
     * attributes or form version leave the period untouched (empty).
     */
    @PayTransactional
    public Optional<UUID> retroSupplement(UUID legalEntityId, LocalDate originMonth, UUID runId) {
        try {
            Built b = build(legalEntityId, originMonth, runId);
            return b.id() == null ? Optional.empty() : Optional.of(b.id());
        } catch (ApiException e) {
            org.slf4j.LoggerFactory.getLogger(PitDeclarationService.class).warn(
                    "PIT_RETRO supplementary 05/KK of legal entity {} month {} not generated: {}", legalEntityId,
                    originMonth, e.getMessage());
            return Optional.empty();
        }
    }

    private record Built(UUID id, List<String> notes) {
    }

    /** {@code retroRunId} null: generated by C&amp;B; else by the approval of that paying run (PAY-P2-18). */
    private Built build(UUID legalEntityId, LocalDate month, UUID retroRunId) {
        LocalDate m = month.withDayOfMonth(1);
        LegalEntityProfiles.Profile le = profile(legalEntityId, m);
        boolean quarterly = "QUARTERLY".equals(le.pitDeclarationFrequency());
        LocalDate start = quarterly ? m.withMonth((m.getMonthValue() - 1) / 3 * 3 + 1) : m;
        if (quarterly) {
            le = profile(legalEntityId, start);
            quarterly = "QUARTERLY".equals(le.pitDeclarationFrequency());
            start = quarterly ? start : m;
        }
        LocalDate end = start.plusMonths(quarterly ? 3 : 1);
        Optional<Declaration> latest = store.latest(legalEntityId, FORM, start);
        if (retroRunId != null && latest.isEmpty()) {
            return new Built(null, List.of());
        }
        if (le.taxCode() == null || le.taxCode().isBlank()) {
            throw ApiException.unprocessable("le-tax-code-missing", "The legal entity has no tax code");
        }
        if (le.taxAuthorityCode() == null || le.taxAuthorityCode().isBlank()) {
            throw ApiException.unprocessable("tax-authority-missing", "The legal entity has no managing tax authority");
        }
        String version = formVersion(legalEntityId, start).version();
        Map<String, String> codes = codes(legalEntityId, start);
        List<String> notes = new ArrayList<>();

        List<Pit05Kk.Entry> entries = new ArrayList<>();
        for (PitStore.Withholding w : pit.ofLegalEntity(legalEntityId, start, end)) {
            entries.add(new Pit05Kk.Entry("P:" + w.personId(), "NON_RESIDENT".equals(w.residency()),
                    "PROGRESSIVE".equals(w.method()), w.taxable(), w.pit()));
        }
        int pending = 0;
        for (CasualStore.Payment p : casual.payments(null, legalEntityId, start, end)) {
            if ("APPROVED".equals(p.status()) || "PAID".equals(p.status())) {
                entries.add(new Pit05Kk.Entry("C:" + p.casualPayeeId(), "FLAT_20".equals(p.withholdingMethod()),
                        false, p.grossAmount(), p.pitAmount()));
            } else if ("DRAFT".equals(p.status())) {
                pending++;
            }
        }
        if (pending > 0) {
            notes.add("casual-payments-not-approved: " + pending);
        }
        // BR-PAY-064 / PAY-P2-18: retro pay taxed in its origin month is declared with the origin period
        for (PitRetroStore.Recalc x : frozenRetro(legalEntityId, start, end)) {
            entries.add(new Pit05Kk.Entry("P:" + x.personId(), "NON_RESIDENT".equals(x.residency()),
                    "RESIDENT".equals(x.residency()), x.taxableDelta(), x.taxDelta()));
        }
        Pit05Kk.Indicators ind = Pit05Kk.compute(entries);
        List<Line> lines = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : ind.values().entrySet()) {
            String code = codes.get(e.getKey());
            lines.add(ind.isCount(e.getKey()) ? new Line(code, null, e.getValue().intValueExact())
                    : new Line(code, e.getValue(), null));
        }

        Declaration header = new Declaration(null, legalEntityId, le.taxCode().strip(), le.taxAuthorityCode().strip(),
                FORM, version, quarterly ? "QUARTER" : "MONTH", start, false, 0, "GENERATED",
                ind.get("HEADCOUNT_TOTAL").intValueExact(), ind.get("TAXABLE_TOTAL"), ind.get("PIT_TOTAL"), null,
                null, null, null, 0);
        UUID id;
        boolean inPlace = latest.isPresent() && OPEN.contains(latest.get().status());
        if (inPlace) {
            id = latest.get().id();
            store.regenerate(id, header);
        } else {
            int seq = store.nextSupplement(legalEntityId, FORM, start);
            if (seq > 0) {
                notes.add("supplementary: the earlier return of the period was exported");
            }
            id = store.insert(withSeq(header, seq));
        }
        store.replaceLines(id, lines);
        if (retroRunId != null) {
            // a new supplementary return waits as DRAFT; a regenerated one keeps its status
            store.markRetro(id, retroRunId, !inPlace);
        }
        return new Built(id, notes);
    }

    /** Returns regenerated in place (not filed yet): C&amp;B's GENERATED and the PIT_RETRO DRAFT (PAY-P2-18). */
    private static final List<String> OPEN = List.of("GENERATED", "DRAFT");

    private List<PitRetroStore.Recalc> frozenRetro(UUID legalEntityId, LocalDate start, LocalDate end) {
        return retro.ofLegalEntity(legalEntityId, start, end.minusMonths(1)).stream()
                .filter(x -> PitStore.FROZEN.contains(x.runStatus())).toList();
    }

    @PayTransactional(readOnly = true)
    public List<DeclarationView> list(UUID legalEntityId, Integer taxYear) {
        scope(legalEntityId);
        return store.list(legalEntityId, taxYear).stream().map(d -> view(d, List.of())).toList();
    }

    @PayTransactional(readOnly = true)
    public DeclarationView get(UUID id) {
        return view(visible(id, false), List.of());
    }

    /** The validated XML of the return; marks a GENERATED return EXPORTED and keeps the file hash. */
    @PayTransactional
    public Export export(UUID id) {
        Declaration d = visible(id, true);
        if ("CANCELLED".equals(d.status())) {
            throw ApiException.conflict("declaration-cancelled", "The return is cancelled");
        }
        LegalEntityProfiles.Profile le = profile(d.legalEntityId(), d.periodStart());
        String formId = formVersion(d.legalEntityId(), d.periodStart()).formId();
        byte[] xml = Pit05KkXml.write(d, store.lines(id), formId, le.legalNameVi(), LocalDate.now(VN));
        Pit05KkXml.validate(xml, xsd(d.legalEntityId(), d.periodStart(), d.formVersion()));
        store.markExported(id, sha256(xml));
        String period = "QUARTER".equals(d.periodType())
                ? d.periodStart().getYear() + "Q" + ((d.periodStart().getMonthValue() - 1) / 3 + 1)
                : d.periodStart().toString().substring(0, 7);
        return new Export("05KK-TNCN_" + d.leTaxCode() + "_" + period
                + (d.supplementary() ? "_BS" + d.supplementSeq() : "") + ".xml", xml);
    }

    /** Records that the customer submitted the exported return on eTax (with the GDT reference when known). */
    @PayTransactional
    public DeclarationView submitted(UUID id, String submissionRef) {
        Declaration d = visible(id, true);
        if (!"EXPORTED".equals(d.status())) {
            throw ApiException.conflict("declaration-not-exported", "Only an exported return can be marked submitted");
        }
        store.setStatus(id, "SUBMITTED", submissionRef == null || submissionRef.isBlank() ? null
                : submissionRef.strip());
        return view(store.find(id, false).orElseThrow(), List.of());
    }

    @PayTransactional
    public DeclarationView cancel(UUID id) {
        Declaration d = visible(id, true);
        if (!OPEN.contains(d.status())) {
            throw ApiException.conflict("declaration-not-cancellable", "Only a return not exported can be cancelled");
        }
        store.setStatus(id, "CANCELLED", null);
        return view(store.find(id, false).orElseThrow(), List.of());
    }

    // ------------------------------------------------------------------------------------------------------------

    record FormVersion(String version, String formId) {
    }

    private FormVersion formVersion(UUID le, LocalDate asOf) {
        Object v = value(le, FORM_VERSION_KEY, asOf).map(x -> x instanceof Map<?, ?> m ? m.get(FORM) : null)
                .orElse(null);
        if (v instanceof Map<?, ?> m && m.get("version") != null) {
            return new FormVersion(m.get("version").toString(),
                    m.get("formId") == null ? "05/KK-TNCN" : m.get("formId").toString());
        }
        if (v != null && !(v instanceof Map<?, ?>)) {
            return new FormVersion(v.toString(), "05/KK-TNCN");
        }
        throw ApiException.unprocessable("form-version-missing", "Legal parameter " + FORM_VERSION_KEY
                + " has no version of " + FORM);
    }

    private Map<String, String> codes(UUID le, LocalDate asOf) {
        Map<String, String> codes = new java.util.LinkedHashMap<>(Pit05Kk.DEFAULT_CODES);
        value(le, INDICATORS_KEY, asOf).ifPresent(v -> {
            if (v instanceof Map<?, ?> m) {
                m.forEach((k, c) -> {
                    if (codes.containsKey(k.toString()) && c != null) {
                        codes.put(k.toString(), c.toString());
                    }
                });
            }
        });
        return codes;
    }

    private String xsd(UUID le, LocalDate asOf, String version) {
        return schemas.xsd(FORM, asOf, version,
                HtkkXml.schemaFor(value(le, XSD_KEY, asOf).orElse(null), version, XSD_KEY));
    }

    private Optional<Object> value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private LegalEntityProfiles.Profile profile(UUID legalEntityId, LocalDate asOf) {
        return Optional.ofNullable(profiles.getIfAvailable()).flatMap(p -> p.asOf(legalEntityId, asOf))
                .orElseThrow(() -> ApiException.notFound("Legal entity", legalEntityId));
    }

    private Declaration visible(UUID id, boolean lock) {
        Declaration d = store.find(id, lock).orElseThrow(() -> ApiException.notFound("PIT return", id));
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(d.legalEntityId()))) {
            throw ApiException.notFound("PIT return", id);
        }
        return d;
    }

    private void scope(UUID legalEntityId) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required");
        }
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }

    private static Declaration withSeq(Declaration d, int seq) {
        return new Declaration(d.id(), d.legalEntityId(), d.leTaxCode(), d.taxAuthorityCode(), d.formCode(),
                d.formVersion(), d.periodType(), d.periodStart(), seq > 0, seq, d.status(), d.headcount(),
                d.taxableTotal(), d.pitTotal(), d.xmlSha256(), d.exportedAt(), d.submissionRef(), d.createdAt(),
                d.version());
    }

    private DeclarationView view(Declaration d, List<String> notes) {
        Map<String, String> byCode = new java.util.HashMap<>();
        codes(d.legalEntityId(), d.periodStart()).forEach((name, code) -> byCode.put(code, name));
        List<IndicatorView> ind = store.lines(d.id()).stream()
                .map(l -> new IndicatorView(byCode.get(l.indicatorCode()), l.indicatorCode(),
                        l.count() != null ? BigDecimal.valueOf(l.count()) : l.amount()))
                .toList();
        LocalDate end = d.periodStart().plusMonths("QUARTER".equals(d.periodType()) ? 3 : 1).minusDays(1);
        PitDeclarationStore.Trigger trigger = store.trigger(d.id());
        List<PitRetroStore.Recalc> rs = frozenRetro(d.legalEntityId(), d.periodStart(), end.plusDays(1));
        RetroSummary retroSummary = new RetroSummary(rs.size(),
                rs.stream().map(PitRetroStore.Recalc::taxableDelta).reduce(BigDecimal.ZERO, BigDecimal::add),
                rs.stream().map(PitRetroStore.Recalc::taxDelta).reduce(BigDecimal.ZERO, BigDecimal::add));
        return new DeclarationView(d.id(), d.legalEntityId(), d.leTaxCode(), d.taxAuthorityCode(), d.formCode(),
                d.formVersion(), d.periodType(), d.periodStart(), end, d.supplementary(), d.supplementSeq(),
                d.status(), d.headcount(), d.taxableTotal(), d.pitTotal(), d.xmlSha256(), d.exportedAt(),
                d.submissionRef(), ind, notes, d.version(), trigger.source(), trigger.runId(), retroSummary);
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
