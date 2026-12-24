package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore.Certificate;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore.Series;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * PIT withholding certificates (BR-PAY-059, BR-PAY-061, US-PAY-082; Phase 1 per R3-02, {@code [verify-legal]} for
 * 2027): for employees (the frozen PIT ledger of the employment at the legal entity) and casual payees (their APPROVED /
 * PAID payments), for a range of months of one tax year (default the whole year).
 * <ul>
 * <li>Numbers: one gap-free series per legal entity × symbol (ký hiệu) with its template code (mẫu số); the number is
 * drawn when the certificate is issued, in the same transaction, under the series row lock; a closed series issues
 * nothing. Certificates are issued directly (no numbered drafts); a cancelled or replaced certificate keeps its
 * number.</li>
 * <li>Blocked when the recipient's personal tax code is missing or invalid ({@link TaxCodes}, BR-PAY-061).</li>
 * <li>Data XML per the tax authority's format ({@link PitCertificateXml}), validated, hashed at issue; regenerated on
 * download from the stored figures and the current identity (names, tax codes are never stored here).</li>
 * <li>An UNSIGNED PDF through Core's document service (template {@link PitDocuments#TEMPLATE}); signature_status is
 * always UNSIGNED: the customer signs and issues outside YourHRM.</li>
 * </ul>
 * Needs {@code pay.pit.declaration} on the legal entity. Employees read their own through {@link PitSelfService}.
 */
@Service
public class PitCertificateService {

    static final String XSD_KEY = "PIT.CERTIFICATE.XSD";
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    public record SeriesRequest(UUID legalEntityId, String templateCode, String symbol) {
    }

    public record SeriesView(UUID id, UUID legalEntityId, String templateCode, String symbol, int lastNo,
            String status, int version) {
    }

    /** {@code fromMonth} / {@code toMonth}: any day of the month; default January / December of the tax year. */
    public record IssueRequest(UUID seriesId, String recipientKind, UUID employmentId, UUID casualPayeeId,
            Integer taxYear, LocalDate fromMonth, LocalDate toMonth, LocalDate issueDate, UUID replacesId) {
    }

    public record CertificateView(UUID id, UUID seriesId, String templateCode, String symbol, int certNo,
            String number, UUID legalEntityId, LocalDate issueDate, String recipientKind, UUID employmentId,
            String employeeNo, String recipientName, UUID casualPayeeId, int taxYear, LocalDate fromMonth,
            LocalDate toMonth, BigDecimal taxable, BigDecimal siDeduction, BigDecimal pitWithheld, String residency,
            String xmlSha256, UUID pdfDocumentId, String signatureStatus, String status, UUID replacesId,
            String cancelReason, Instant cancelledAt, int version) {
    }

    public record CancelRequest(String reason) {
    }

    public record Xml(String fileName, byte[] xml) {
    }

    private final PitCertificateStore store;
    private final PitStore pit;
    private final CasualStore casual;
    private final ProjectionStore projections;
    private final PayPiiCipher cipher;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final ObjectProvider<LegalParameters> legal;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final ObjectProvider<DocumentGeneration> generation;
    private final ObjectProvider<Documents> documents;
    private final ObjectProvider<AuditLog> audit;
    private final PayAccess access;

    PitCertificateService(PitCertificateStore store, PitStore pit, CasualStore casual, ProjectionStore projections,
            PayPiiCipher cipher, AuthorizationService authz, BusinessClock clock,
            ObjectProvider<LegalParameters> legal, ObjectProvider<LegalEntityProfiles> profiles,
            ObjectProvider<StatutoryIdentities> identities, ObjectProvider<DocumentGeneration> generation,
            ObjectProvider<Documents> documents, ObjectProvider<AuditLog> audit, PayAccess access) {
        this.access = access;
        this.store = store;
        this.pit = pit;
        this.casual = casual;
        this.projections = projections;
        this.cipher = cipher;
        this.authz = authz;
        this.clock = clock;
        this.legal = legal;
        this.profiles = profiles;
        this.identities = identities;
        this.generation = generation;
        this.documents = documents;
        this.audit = audit;
    }

    // ------------------------------------------------------------------------------------------------ series

    @PayTransactional
    public SeriesView createSeries(SeriesRequest r) {
        if (r.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required");
        }
        scope(r.legalEntityId());
        String template = r.templateCode() == null ? "" : r.templateCode().strip();
        String symbol = r.symbol() == null ? "" : r.symbol().strip().toUpperCase(Locale.ROOT);
        if (template.isEmpty() || template.length() > 20) {
            throw ApiException.unprocessable("certificate-template-required",
                    "The template code (mẫu số) is required, at most 20 characters");
        }
        if (!symbol.matches("[A-Z0-9/\\-]{1,20}")) {
            throw ApiException.unprocessable("certificate-symbol-invalid",
                    "The symbol (ký hiệu) has 1 to 20 letters, digits, '/' or '-'");
        }
        if (store.seriesExists(r.legalEntityId(), symbol)) {
            throw ApiException.conflict("certificate-series-exists",
                    "The legal entity already has a series with symbol " + symbol);
        }
        UUID id = store.insertSeries(r.legalEntityId(), template, symbol);
        return seriesView(store.series(id).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public List<SeriesView> seriesOf(UUID legalEntityId) {
        scope(legalEntityId);
        return store.seriesOf(legalEntityId).stream().map(PitCertificateService::seriesView).toList();
    }

    @PayTransactional
    public SeriesView closeSeries(UUID id) {
        Series s = visibleSeries(id);
        store.closeSeries(id);
        return seriesView(store.series(s.id()).orElseThrow());
    }

    // ------------------------------------------------------------------------------------------ certificates

    /** Issues a certificate: checks the tax code, sums the year's withholding, draws the number, builds the XML. */
    @PayTransactional
    public CertificateView issue(IssueRequest r) {
        if (r.seriesId() == null) {
            throw ApiException.unprocessable("certificate-series-required", "The certificate series is required");
        }
        Series s = visibleSeries(r.seriesId());
        if (!"ACTIVE".equals(s.status())) {
            throw ApiException.conflict("certificate-series-closed", "The series " + s.symbol() + " is closed");
        }
        if (r.taxYear() == null) {
            throw ApiException.unprocessable("certificate-tax-year-required", "The tax year is required");
        }
        int year = r.taxYear();
        LocalDate from = (r.fromMonth() == null ? LocalDate.of(year, 1, 1) : r.fromMonth()).withDayOfMonth(1);
        LocalDate to = (r.toMonth() == null ? LocalDate.of(year, 12, 1) : r.toMonth()).withDayOfMonth(1);
        if (from.getYear() != year || to.getYear() != year || to.isBefore(from)) {
            throw ApiException.unprocessable("certificate-months-invalid",
                    "The months must be within the tax year, from before to");
        }
        String kind = r.recipientKind() == null ? (r.casualPayeeId() != null ? "CASUAL" : "EMPLOYEE")
                : r.recipientKind().strip().toUpperCase(Locale.ROOT);
        Certificate replaced = null;
        if (r.replacesId() != null) {
            replaced = store.find(r.replacesId(), true).filter(c -> c.legalEntityId().equals(s.legalEntityId()))
                    .orElseThrow(() -> ApiException.notFound("PIT certificate", r.replacesId()));
            if (!"ISSUED".equals(replaced.status())) {
                throw ApiException.conflict("certificate-not-issued", "Only an ISSUED certificate can be replaced");
            }
        }
        Recipient who = recipient(kind, r.employmentId(), r.casualPayeeId(), s.legalEntityId());
        if (who.employmentId() != null && !access.employmentVisible(who.employmentId(),
                new PayAccess.Window(from, to.plusMonths(1)))) {
            throw ApiException.notFound("employment", who.employmentId());
        }
        if (replaced != null && !(java.util.Objects.equals(replaced.employmentId(), who.employmentId())
                && java.util.Objects.equals(replaced.casualPayeeId(), who.casualPayeeId()))) {
            throw ApiException.unprocessable("certificate-replacement-recipient",
                    "A replacement is issued to the same recipient");
        }
        TaxCodes.problem(who.taxCode()).ifPresent(p -> {
            throw ApiException.unprocessable("certificate-tax-code-invalid",
                    "The recipient's personal tax code is missing or invalid (" + p + "); fix it in "
                            + ("EMPLOYEE".equals(kind) ? "People" : "the casual payee register") + " (BR-PAY-061)",
                    Map.of("problem", p));
        });
        Amounts a = amounts(who, s.legalEntityId(), from, to);
        if (a.taxable().signum() == 0 && a.withheld().signum() == 0) {
            throw ApiException.unprocessable("certificate-no-income",
                    "No income was paid to the recipient in the months (frozen runs / approved casual payments)");
        }
        int no = store.allocate(s.id())
                .orElseThrow(() -> ApiException.conflict("certificate-series-closed", "The series is closed"));
        LocalDate issueDate = r.issueDate() == null ? clock.today() : r.issueDate();
        UUID id = Ids.newId();
        Certificate c = new Certificate(id, s.id(), no, s.legalEntityId(), issueDate, kind, who.employmentId(),
                who.personId(), who.casualPayeeId(), year, from, to, a.taxable(), a.withheld(), a.insurance(),
                a.residency(), null, null, "UNSIGNED", "ISSUED", replaced == null ? null : replaced.id(), null, null,
                s.templateCode(), s.symbol(), null, 0);
        byte[] xml = xml(c, who, replaced);
        if (replaced != null) {
            store.close(replaced.id(), "REPLACED", "replaced by " + s.symbol() + " " + PitCertificateXml.number(no));
        }
        store.insert(withSha(c, sha256(xml)));
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new AuditLog.BusinessAction("ISSUE", "pay", "pit_certificate", id, s.legalEntityId(),
                    Map.of("symbol", s.symbol(), "number", String.valueOf(no), "recipientKind", kind)));
        }
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public CertificateView get(UUID id) {
        return view(visible(id, false));
    }

    @PayTransactional(readOnly = true)
    public List<CertificateView> list(UUID legalEntityId, Integer taxYear, UUID employmentId, UUID casualPayeeId) {
        scope(legalEntityId);
        return access.visible(store.list(legalEntityId, taxYear, employmentId, casualPayeeId),
                Certificate::employmentId, PitCertificateService::window).stream().map(this::view).toList();
    }

    /**
     * The certificates of a legal entity's tax year for the signing screen (PAY-P2-23): the caller checked
     * {@code pay.pit.view} on the legal entity; the employment scope applies.
     */
    public List<CertificateView> listForSigning(UUID legalEntityId, Integer taxYear) {
        return access.visible(store.list(legalEntityId, taxYear, null, null), Certificate::employmentId,
                PitCertificateService::window).stream().map(this::view).toList();
    }

    /** ISSUED → CANCELLED with a reason; the number stays used (no gap). */
    @PayTransactional
    public CertificateView cancel(UUID id, CancelRequest r) {
        Certificate c = visible(id, true);
        if (!"ISSUED".equals(c.status())) {
            throw ApiException.conflict("certificate-not-issued", "Only an ISSUED certificate can be cancelled");
        }
        String reason = r == null || r.reason() == null || r.reason().isBlank() ? null : r.reason().strip();
        if (reason == null) {
            throw ApiException.unprocessable("certificate-cancel-reason-required", "Give the reason of the cancellation");
        }
        store.close(id, "CANCELLED", reason);
        return view(store.find(id, false).orElseThrow());
    }

    /** The data XML of the certificate (regenerated from the stored figures and the current identity). */
    @PayTransactional(readOnly = true)
    public Xml xml(UUID id) {
        return xmlOf(visible(id, false));
    }

    /** The data XML of a certificate the caller may read (PAY-P2-23: the signer needs no pay.pit.declaration). */
    public Xml xmlOf(Certificate c) {
        Recipient who = recipient(c.recipientKind(), c.employmentId(), c.casualPayeeId(), c.legalEntityId());
        Certificate replaced = c.replacesId() == null ? null : store.find(c.replacesId(), false).orElse(null);
        return new Xml("CTTNCN_" + c.symbol().replaceAll("[^A-Za-z0-9-]", "-") + "_"
                + PitCertificateXml.number(c.certNo()) + ".xml", xml(c, who, replaced));
    }

    /** Generates the UNSIGNED PDF through Core's document service and links it to the certificate. */
    @PayTransactional
    public CertificateView pdf(UUID id) {
        Certificate c = visible(id, true);
        if (!"ISSUED".equals(c.status())) {
            throw ApiException.conflict("certificate-not-issued", "Only an ISSUED certificate has a PDF");
        }
        DocumentGeneration g = generation.getIfAvailable();
        if (g == null) {
            throw ApiException.unprocessable("document-service-unavailable", "Core's document service is not available");
        }
        Recipient who = recipient(c.recipientKind(), c.employmentId(), c.casualPayeeId(), c.legalEntityId());
        Map<String, Object> data = new HashMap<>();
        Certificate replaced = c.replacesId() == null ? null : store.find(c.replacesId(), false).orElse(null);
        data.put("cert.template_code", c.templateCode());
        data.put("cert.symbol", c.symbol());
        data.put("cert.no", PitCertificateXml.number(c.certNo()));
        data.put("cert.issue_date", VN.format(c.issueDate()));
        data.put("cert.signature_note", "SIGNED".equals(c.signatureStatus()) ? "Đã ký số / Digitally signed"
                : "Chưa ký số / Unsigned"); // BR-PAY-059 P2 (Dev3 pay-p2)
        data.put("cert.replaces", replaced == null ? ""
                : replaced.symbol() + " " + PitCertificateXml.number(replaced.certNo()));
        data.put("recipient.full_name", nz(who.name()));
        data.put("recipient.tax_code", nz(TaxCodes.normalise(who.taxCode())));
        data.put("recipient.id_no", nz(who.idNo()));
        data.put("recipient.nationality", nz(who.nationality()));
        data.put("recipient.residency_vi", "NON_RESIDENT".equals(c.residency()) ? "Không cư trú" : "Cư trú");
        data.put("income.kind_vi", "CASUAL".equals(c.recipientKind()) ? "Thu nhập vãng lai" : "Tiền lương, tiền công");
        data.put("income.from_month", MONTH.format(c.fromMonth()));
        data.put("income.to_month", MONTH.format(c.toMonth()));
        data.put("income.year", String.valueOf(c.taxYear()));
        data.put("income.taxable", money(c.taxable()));
        data.put("income.insurance", money(c.siDeduction()));
        data.put("income.pit_withheld", money(c.pitWithheld()));
        data.put("income.received", money(c.taxable().subtract(c.pitWithheld())));
        DocumentGeneration.Generated doc = g.generate(new DocumentGeneration.GenerateRequest(PitDocuments.TEMPLATE,
                c.legalEntityId(), c.id(), c.personId(), "Chứng từ khấu trừ thuế TNCN " + c.symbol() + " "
                        + PitCertificateXml.number(c.certNo()), c.issueDate(), data));
        store.setPdf(id, doc.documentId());
        return view(store.find(id, false).orElseThrow());
    }

    /** A short-lived download link of the certificate's PDF (Core re-checks {@code pay.pit.view} on the owner). */
    @PayTransactional(readOnly = true)
    public Documents.DownloadLink pdfLink(UUID id) {
        return link(visible(id, false));
    }

    Documents.DownloadLink link(Certificate c) {
        if (c.pdfDocumentId() == null) {
            throw ApiException.conflict("certificate-pdf-missing", "The certificate's PDF has not been generated yet");
        }
        return documents.getObject().downloadLink(c.pdfDocumentId(), null);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** The recipient: identifiers decrypted for this use only (never stored, never logged). */
    record Recipient(UUID employmentId, UUID personId, UUID casualPayeeId, String name, String taxCode, String idNo,
            String nationality, String employeeNo) {
    }

    private record Amounts(BigDecimal taxable, BigDecimal insurance, BigDecimal withheld, String residency) {
    }

    Recipient recipient(String kind, UUID employmentId, UUID casualPayeeId, UUID legalEntityId) {
        if ("EMPLOYEE".equals(kind)) {
            ProfileRow p = employmentId == null ? null : projections.profile(employmentId).orElse(null);
            if (p == null || !p.legalEntityId().equals(legalEntityId)) {
                throw ApiException.notFound("employment", employmentId);
            }
            StatutoryIdentities ids = identities.getIfAvailable();
            StatutoryIdentities.Identity i = ids == null ? null
                    : ids.identities(List.of(p.personId()), "pay.PIT_CERTIFICATE", legalEntityId).get(p.personId());
            return new Recipient(employmentId, p.personId(), null,
                    i != null && i.fullName() != null ? i.fullName() : p.fullName(), i == null ? null : i.taxCode(),
                    i == null ? null : i.nationalId(), i == null ? null : i.nationalityCode(), p.employeeNo());
        }
        if ("CASUAL".equals(kind)) {
            CasualStore.Payee p = casualPayeeId == null ? null : casual.payee(casualPayeeId).orElse(null);
            if (p == null) {
                throw ApiException.notFound("casual payee", casualPayeeId);
            }
            PayPiiCipher.Subject sub = PayPiiCipher.Subject.casualPayee(TenantContext.current().tenantId(), p.id());
            return new Recipient(null, p.hrPersonId(), p.id(), p.fullName(),
                    cipher.decrypt(sub, "tax_code", p.taxCodeEnc(), p.keyVersion()),
                    cipher.decrypt(sub, "national_id", p.nationalIdEnc(), p.keyVersion()), null, null);
        }
        throw ApiException.unprocessable("invalid-recipient-kind", "The recipient kind is EMPLOYEE or CASUAL");
    }

    private Amounts amounts(Recipient who, UUID legalEntityId, LocalDate from, LocalDate to) {
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal insurance = BigDecimal.ZERO;
        BigDecimal withheld = BigDecimal.ZERO;
        String residency = "RESIDENT";
        if (who.employmentId() != null) {
            for (PitStore.Withholding w : pit.ofLegalEntity(legalEntityId, from, to.plusMonths(1))) {
                if (w.employmentId().equals(who.employmentId())) {
                    taxable = taxable.add(nz(w.taxable()));
                    insurance = insurance.add(nz(w.siDeduction()));
                    withheld = withheld.add(nz(w.pit()));
                    residency = w.residency();
                }
            }
        } else {
            for (CasualStore.Payment p : casual.payments(who.casualPayeeId(), legalEntityId, from, to.plusMonths(1))) {
                if ("APPROVED".equals(p.status()) || "PAID".equals(p.status())) {
                    taxable = taxable.add(nz(p.grossAmount()));
                    withheld = withheld.add(nz(p.pitAmount()));
                    if ("FLAT_20".equals(p.withholdingMethod())) {
                        residency = "NON_RESIDENT";
                    }
                }
            }
        }
        return new Amounts(taxable, insurance, withheld, residency);
    }

    private byte[] xml(Certificate c, Recipient who, Certificate replaced) {
        LegalEntityProfiles.Profile le = Optional.ofNullable(profiles.getIfAvailable())
                .flatMap(p -> p.asOf(c.legalEntityId(), c.issueDate()))
                .orElseThrow(() -> ApiException.notFound("Legal entity", c.legalEntityId()));
        if (le.taxCode() == null || le.taxCode().isBlank()) {
            throw ApiException.unprocessable("le-tax-code-missing", "The legal entity has no tax code");
        }
        byte[] xml = PitCertificateXml.write(new PitCertificateXml.Data(c.templateCode(), c.symbol(),
                PitCertificateXml.number(c.certNo()), c.issueDate(), le.legalNameVi(), le.taxCode().strip(),
                who.name(), TaxCodes.normalise(who.taxCode()), who.idNo(), who.nationality(),
                "NON_RESIDENT".equals(c.residency()), c.recipientKind().equals("CASUAL") ? "CASUAL" : "SALARY",
                c.fromMonth(), c.toMonth(), c.taxYear(), c.taxable(), c.siDeduction(), c.pitWithheld(),
                replaced == null ? null : replaced.symbol(),
                replaced == null ? null : PitCertificateXml.number(replaced.certNo())));
        LegalParameters lp = legal.getIfAvailable();
        String xsd = HtkkXml.schemaFor(lp == null ? null : lp.value(XSD_KEY, new LegalParameters.Scope(
                c.legalEntityId(), null), c.issueDate()).map(LegalParameters.Value::value).orElse(null),
                c.templateCode(), XSD_KEY);
        PitCertificateXml.validate(xml, xsd);
        return xml;
    }

    CertificateView view(Certificate c) {
        String name = null;
        String employeeNo = null;
        if (c.employmentId() != null) {
            Optional<ProfileRow> p = projections.profile(c.employmentId());
            name = p.map(ProfileRow::fullName).orElse(null);
            employeeNo = p.map(ProfileRow::employeeNo).orElse(null);
        } else if (c.casualPayeeId() != null) {
            name = casual.payee(c.casualPayeeId()).map(CasualStore.Payee::fullName).orElse(null);
        }
        return new CertificateView(c.id(), c.seriesId(), c.templateCode(), c.symbol(), c.certNo(),
                PitCertificateXml.number(c.certNo()), c.legalEntityId(), c.issueDate(), c.recipientKind(),
                c.employmentId(), employeeNo, name, c.casualPayeeId(), c.taxYear(), c.fromMonth(), c.toMonth(),
                c.taxable(), c.siDeduction(), c.pitWithheld(), c.residency(), c.xmlSha256(), c.pdfDocumentId(),
                c.signatureStatus(), c.status(), c.replacesId(), c.cancelReason(), c.cancelledAt(), c.version());
    }

    private static SeriesView seriesView(Series s) {
        return new SeriesView(s.id(), s.legalEntityId(), s.templateCode(), s.symbol(), s.lastNo(), s.status(),
                s.version());
    }

    private Series visibleSeries(UUID id) {
        Series s = store.series(id).orElseThrow(() -> ApiException.notFound("certificate series", id));
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(s.legalEntityId()))) {
            throw ApiException.notFound("certificate series", id);
        }
        return s;
    }

    private Certificate visible(UUID id, boolean lock) {
        Certificate c = store.find(id, lock).orElseThrow(() -> ApiException.notFound("PIT certificate", id));
        if (!authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(c.legalEntityId()))
                || !access.employmentVisible(c.employmentId(), window(c))) {
            throw ApiException.notFound("PIT certificate", id);
        }
        return c;
    }

    /** A certificate concerns the employment in its months (BR-PAY-120, P19-01). */
    static PayAccess.Window window(Certificate c) {
        return new PayAccess.Window(c.fromMonth(), c.toMonth() == null ? null : c.toMonth().plusMonths(1));
    }

    private void scope(UUID legalEntityId) {
        if (legalEntityId == null
                || !authz.can(PayrollPermissions.PIT_DECLARATION, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private static Certificate withSha(Certificate c, String sha) {
        return new Certificate(c.id(), c.seriesId(), c.certNo(), c.legalEntityId(), c.issueDate(), c.recipientKind(),
                c.employmentId(), c.personId(), c.casualPayeeId(), c.taxYear(), c.fromMonth(), c.toMonth(), c.taxable(),
                c.pitWithheld(), c.siDeduction(), c.residency(), sha, c.pdfDocumentId(), c.signatureStatus(),
                c.status(), c.replacesId(), c.cancelReason(), c.cancelledAt(), c.templateCode(), c.symbol(),
                c.createdAt(), c.version());
    }

    private static String money(BigDecimal v) {
        DecimalFormat f = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.of("vi", "VN")));
        return f.format((v == null ? BigDecimal.ZERO : v).setScale(0, RoundingMode.HALF_UP));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
