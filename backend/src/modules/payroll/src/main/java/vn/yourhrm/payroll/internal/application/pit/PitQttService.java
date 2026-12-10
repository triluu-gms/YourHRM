package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService.LineView;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Qtt;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore.Finalisation;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore.Line;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The 05/QTT-TNCN return of an approved finalisation (BR-PAY-057, NFR-PAY-010, US-PAY-081): the main-form indicators
 * from the annex lines ({@link Pit05Qtt}), their reconciliation with the year's 05/KK-TNCN returns (differences and
 * months without a return are reported, not blocking), and the XML with the annexes 05-1/05-2/05-3 for HTKK / eTax.
 *
 * <p>Export is allowed from APPROVED (and repeated from EXPORTED); it validates the XML against the form schema, keeps
 * its SHA-256 and the form version and marks the finalisation EXPORTED; the customer then records the eTax reference
 * (SUBMITTED). A later calculation of the year starts a supplementary finalisation ({@code loaiTKhai = B}) with the full
 * corrected figures (see {@link PitFinalisationService#calculate}). The individuals' names and tax codes are read from
 * People ({@link StatutoryIdentities}, a sensitive read per person) and the casual payees' from their encrypted
 * columns at export, written only into the file, never stored or logged. Legal pack values ({@code [verify-legal]}):
 * {@code PIT.FORM_VERSION} {@code {"05_QTT": "<version>" | {"version", "formId"}}} (required),
 * {@code PIT.05_QTT.INDICATORS} (indicator name to form code, default {@link Pit05Qtt#DEFAULT_CODES}),
 * {@code PIT.05_QTT.XSD} (schema text, default the bundled one). Needs {@code pay.pit.declaration} on the legal entity.
 */
@Service
public class PitQttService {

    public static final String FORM = "05_QTT";
    static final String INDICATORS_KEY = "PIT.05_QTT.INDICATORS";
    static final String XSD_KEY = "PIT.05_QTT.XSD";

    public record IndicatorView(String name, String code, BigDecimal value) {
    }

    public record KkView(UUID declarationId, LocalDate periodStart, String periodType, int supplementSeq,
            String status, BigDecimal taxable, BigDecimal pit) {
    }

    public record ReturnView(UUID finalisationId, UUID legalEntityId, int taxYear, String status,
            boolean supplementary, int supplementSeq, String formVersion, List<IndicatorView> indicators,
            Pit05Qtt.Reconciliation reconciliation, List<KkView> returns, List<String> notes) {
    }

    public record Export(String fileName, byte[] xml) {
    }

    private final PitFinalisationStore store;
    private final PitFinalisationService finalisations;
    private final PitDeclarationStore declarations;
    private final CasualStore casual;
    private final PayPiiCipher cipher;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final ObjectProvider<AuditLog> audit;
    private final PayAccess access;

    private final TemplateSchemas schemas;

    PitQttService(PitFinalisationStore store, PitFinalisationService finalisations, PitDeclarationStore declarations,
            CasualStore casual, PayPiiCipher cipher, AuthorizationService authz, BusinessClock clock,
            ObjectProvider<LegalParameters> legal, ObjectProvider<LegalEntityProfiles> profiles,
            ObjectProvider<StatutoryIdentities> identities, ObjectProvider<AuditLog> audit, PayAccess access,
            TemplateSchemas schemas) {
        this.schemas = schemas;
        this.access = access;
        this.store = store;
        this.finalisations = finalisations;
        this.declarations = declarations;
        this.casual = casual;
        this.cipher = cipher;
        this.authz = authz;
        this.clock = clock;
        this.legal = legal;
        this.profiles = profiles;
        this.identities = identities;
        this.audit = audit;
    }

    /** The main-form indicators and the reconciliation with the 05/KK returns of the year. */
    @PayTransactional(readOnly = true)
    public ReturnView form(UUID id) {
        Finalisation f = visible(id, false);
        // indicators are legal-entity totals: every line counts (BR-PAY-120, P19-02)
        List<LineView> lines = finalisations.view(f, true).lines();
        Pit05Qtt.Indicators ind = Pit05Qtt.compute(entries(lines));
        Map<String, String> codes = codes(f.legalEntityId(), yearEnd(f));
        List<IndicatorView> iv = new ArrayList<>();
        ind.values().forEach((name, value) -> iv.add(new IndicatorView(name, codes.get(name), value)));
        List<KkView> kk = latestReturns(f);
        Pit05Qtt.Reconciliation rec = Pit05Qtt.reconcile(f.taxYear(), ind, kk.stream()
                .map(k -> new Pit05Qtt.KkReturn(k.periodStart(), "QUARTER".equals(k.periodType()) ? 3 : 1,
                        k.status(), k.taxable(), k.pit()))
                .toList());
        List<String> notes = new ArrayList<>();
        if (rec.taxableDifference().signum() != 0 || rec.pitDifference().signum() != 0) {
            notes.add("kk-difference: the finalisation's totals differ from the 05/KK returns of the year");
        }
        if (!rec.monthsWithoutReturn().isEmpty()) {
            notes.add("kk-months-without-return: " + rec.monthsWithoutReturn().size()
                    + " (e.g. before go-live; opening balances count in the finalisation only)");
        }
        if (lines.stream().anyMatch(l -> l.notes().stream().anyMatch(n -> n.startsWith("group-transfer")))) {
            notes.add("group-transfer: income of other legal entities is included for transferred employees");
        }
        if (kk.stream().anyMatch(k -> "GENERATED".equals(k.status()))) {
            notes.add("kk-not-exported: some 05/KK returns of the year are not exported yet");
        }
        return new ReturnView(f.id(), f.legalEntityId(), f.taxYear(), f.status(), f.supplementary(),
                f.supplementSeq(), f.formVersion(), iv, rec, kk, notes);
    }

    /** The validated XML of an APPROVED (or EXPORTED) finalisation; marks it EXPORTED and keeps the hash. */
    @PayTransactional
    public Export export(UUID id) {
        Finalisation f = visible(id, true);
        if (!"APPROVED".equals(f.status()) && !"EXPORTED".equals(f.status())) {
            throw ApiException.conflict("finalisation-not-approved",
                    "Only an APPROVED finalisation can be exported (it is " + f.status() + ")");
        }
        LocalDate asOf = yearEnd(f);
        LegalEntityProfiles.Profile le = Optional.ofNullable(profiles.getIfAvailable())
                .flatMap(p -> p.asOf(f.legalEntityId(), asOf))
                .orElseThrow(() -> ApiException.notFound("Legal entity", f.legalEntityId()));
        PitDeclarationService.FormVersion fv = formVersion(f.legalEntityId(), asOf);
        List<LineView> lines = finalisations.view(f, true).lines();
        // the file names every employee: only a user who may see all of them gets it (BR-PAY-120, P19-02)
        access.requireAll(lines, LineView::employmentId, l -> PayAccess.Window.year(f.taxYear()), "05/QTT-TNCN file");
        Map<String, String> codes = codes(f.legalEntityId(), asOf);
        Pit05Qtt.Indicators ind = Pit05Qtt.compute(entries(lines));
        List<Pit05QttXml.Indicator> indicators = new ArrayList<>();
        ind.values().forEach((name, v) -> indicators.add(new Pit05QttXml.Indicator(codes.get(name), v,
                ind.isCount(name))));

        Set<UUID> persons = new LinkedHashSet<>();
        Map<UUID, UUID> personOf = new LinkedHashMap<>();
        for (Line l : store.lines(f.id())) {
            if (l.personId() != null) {
                persons.add(l.personId());
                personOf.put(l.id(), l.personId());
            }
        }
        StatutoryIdentities ids = identities.getIfAvailable();
        Map<UUID, StatutoryIdentities.Identity> who = ids == null || persons.isEmpty() ? Map.of()
                : ids.identities(persons, "pay.05_QTT", f.legalEntityId());
        List<Pit05QttXml.Resident> residents = new ArrayList<>();
        List<Pit05QttXml.Flat> flats = new ArrayList<>();
        List<Pit05QttXml.Dependant> dependants = new ArrayList<>();
        for (LineView l : lines) {
            StatutoryIdentities.Identity i = who.get(personOf.get(l.id()));
            String name = i != null && i.fullName() != null ? i.fullName() : l.fullName();
            String taxCode = i == null ? null : validCode(i.taxCode());
            String idNo = i == null ? null : i.nationalId();
            switch (l.annexCode()) {
                case PitFinalisationService.ANNEX_RESIDENT -> residents.add(new Pit05QttXml.Resident(nn(name), taxCode,
                        idNo, l.authorised(), l.taxable(), l.selfMonths(), l.dependantMonths(), l.familyDeduction(),
                        l.siDeduction(), l.otherDeduction(), l.assessable(), l.pitWithheld(), l.pitDue(),
                        l.payable(), l.refund()));
                case PitQttAnnexes.ANNEX_FLAT -> {
                    if (l.casualPayeeId() != null) {
                        CasualStore.Payee p = casual.payee(l.casualPayeeId()).orElse(null);
                        PayPiiCipher.Subject s = PayPiiCipher.Subject.casualPayee(TenantContext.current().tenantId(),
                                l.casualPayeeId());
                        name = p == null ? null : p.fullName();
                        taxCode = p == null ? null
                                : validCode(cipher.decrypt(s, "tax_code", p.taxCodeEnc(), p.keyVersion()));
                        idNo = p == null ? null
                                : cipher.decrypt(s, "national_id", p.nationalIdEnc(), p.keyVersion());
                    }
                    flats.add(new Pit05QttXml.Flat(nn(name), taxCode, idNo, l.nonResident(), l.taxable(),
                            l.pitWithheld()));
                }
                case PitQttAnnexes.ANNEX_DEPENDANTS -> dependants.add(new Pit05QttXml.Dependant(nn(name), taxCode,
                        null, null, null, null, l.relationshipCode(), l.fromMonth(), l.toMonth()));
                default -> {
                }
            }
        }
        byte[] xml = Pit05QttXml.write(new Pit05QttXml.Header(fv.formId(), fv.version(), f.supplementary(),
                f.supplementSeq(), f.taxYear(), f.taxAuthorityCode(), f.leTaxCode(), le.legalNameVi(), clock.today()),
                indicators, residents, flats, dependants);
        Pit05QttXml.validate(xml, schemas.xsd(FORM, asOf, fv.version(),
                HtkkXml.schemaFor(value(f.legalEntityId(), XSD_KEY, asOf).orElse(null), fv.version(), XSD_KEY)));
        store.markExported(id, fv.version(), sha256(xml));
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new AuditLog.BusinessAction("EXPORT", "pay", "pit_finalisation", id, f.legalEntityId(),
                    Map.of("form", "05_QTT", "individuals", String.valueOf(residents.size() + flats.size()))));
        }
        return new Export("05QTT-TNCN_" + f.leTaxCode() + "_" + f.taxYear()
                + (f.supplementary() ? "_BS" + f.supplementSeq() : "") + ".xml", xml);
    }

    /** Records that the customer submitted the exported return on eTax (with the GDT reference when known). */
    @PayTransactional
    public PitFinalisationService.FinalisationView submitted(UUID id, String submissionRef) {
        Finalisation f = visible(id, true);
        if (!"EXPORTED".equals(f.status())) {
            throw ApiException.conflict("finalisation-not-exported",
                    "Only an exported finalisation can be marked submitted");
        }
        store.markSubmitted(id, submissionRef == null || submissionRef.isBlank() ? null : submissionRef.strip());
        return finalisations.view(store.find(id, false).orElseThrow());
    }

    // ------------------------------------------------------------------------------------------------------------

    static List<Pit05Qtt.Entry> entries(List<LineView> lines) {
        List<Pit05Qtt.Entry> out = new ArrayList<>();
        for (LineView l : lines) {
            String who = l.casualPayeeId() != null ? "C:" + l.casualPayeeId() : "E:" + l.employmentId();
            if (PitFinalisationService.ANNEX_RESIDENT.equals(l.annexCode())) {
                out.add(new Pit05Qtt.Entry(who, false, true, l.authorised(), l.taxable(), l.pitWithheld(), l.pitDue(),
                        l.payable(), l.refund()));
            } else if (PitQttAnnexes.ANNEX_FLAT.equals(l.annexCode())) {
                out.add(new Pit05Qtt.Entry(who, l.nonResident(), false, false, l.taxable(), l.pitWithheld(), null,
                        null, null));
            }
        }
        return out;
    }

    /** The latest non-cancelled 05/KK return of each period of the year. */
    private List<KkView> latestReturns(Finalisation f) {
        Map<LocalDate, Declaration> latest = new LinkedHashMap<>();
        for (Declaration d : declarations.list(f.legalEntityId(), f.taxYear())) {
            if (!"CANCELLED".equals(d.status())) {
                latest.put(d.periodStart(), d); // ordered by period then supplement
            }
        }
        return latest.values().stream().map(d -> new KkView(d.id(), d.periodStart(), d.periodType(),
                d.supplementSeq(), d.status(), d.taxableTotal(), d.pitTotal())).toList();
    }

    private static String validCode(String code) {
        return code == null || !TaxCodes.valid(code) ? null : TaxCodes.normalise(code);
    }

    private static String nn(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    private static LocalDate yearEnd(Finalisation f) {
        return LocalDate.of(f.taxYear(), 12, 31);
    }

    private PitDeclarationService.FormVersion formVersion(UUID le, LocalDate asOf) {
        Object v = value(le, PitDeclarationService.FORM_VERSION_KEY, asOf)
                .map(x -> x instanceof Map<?, ?> m ? m.get(FORM) : null).orElse(null);
        if (v instanceof Map<?, ?> m && m.get("version") != null) {
            return new PitDeclarationService.FormVersion(m.get("version").toString(),
                    m.get("formId") == null ? "05/QTT-TNCN" : m.get("formId").toString());
        }
        if (v != null && !(v instanceof Map<?, ?>)) {
            return new PitDeclarationService.FormVersion(v.toString(), "05/QTT-TNCN");
        }
        throw ApiException.unprocessable("form-version-missing", "Legal parameter "
                + PitDeclarationService.FORM_VERSION_KEY + " has no version of " + FORM);
    }

    private Map<String, String> codes(UUID le, LocalDate asOf) {
        Map<String, String> codes = new LinkedHashMap<>(Pit05Qtt.DEFAULT_CODES);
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

    private Optional<Object> value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private Finalisation visible(UUID id, boolean lock) {
        Finalisation f = store.find(id, lock).orElseThrow(() -> ApiException.notFound("PIT finalisation", id));
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(f.legalEntityId()))) {
            throw ApiException.notFound("PIT finalisation", id);
        }
        return f;
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
