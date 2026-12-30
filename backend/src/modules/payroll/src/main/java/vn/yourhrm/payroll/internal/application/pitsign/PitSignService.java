package vn.yourhrm.payroll.internal.application.pitsign;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.core.api.SegregationOfDuties;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService;
import vn.yourhrm.payroll.internal.application.pit.PitDocuments;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore;
import vn.yourhrm.payroll.internal.infra.pit.PitCertificateStore.Certificate;
import vn.yourhrm.payroll.internal.infra.pitsign.PitSignStore;
import vn.yourhrm.payroll.internal.infra.pitsign.PitSignStore.Sign;
import vn.yourhrm.payroll.internal.infra.pitsign.PitSignStore.Transmission;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Digital signature and transmission of PIT withholding certificates (BR-PAY-059 Phase 2, {@code [verify-legal]}).
 * Phase 1 issues, cancels and replaces certificates UNSIGNED ({@link PitCertificateService}); here an ISSUED
 * certificate's data XML is signed through {@link PitCertificateSigner} (PENDING → SIGNED | FAILED; a failed or
 * cancelled attempt can be retried, a SIGNED one is final and sets the certificate's {@code signature_status}); the
 * signed XML is kept in Core's document service. A signed ISSUED certificate (a replacement included: its XML names the
 * replaced one) is transmitted to the tax authority through {@link TaxAuthorityGateway} (kind ISSUE); a certificate
 * cancelled after it was accepted gets a CANCEL notice, and so does a replaced one, before its replacement (PAY-P2-22,
 * configurable). SENT answers are refreshed on demand.
 *
 * <p>Nothing happens unless someone signs, and without the adapters every write answers 503 (feature off by
 * default). Issuing stays with {@code pay.pit.declaration} (Phase 1); signing and sending need only
 * {@code pay.pit_sign.execute} plus {@code pay.pit.view} on the legal entity, reading {@code pay.pit.view} (decision
 * PAY-P2-23). The issuer signing its own certificate is a segregation-of-duties WARN by default, a BLOCK when the
 * tenant's Core SoD rule says so ({@link #SOD_RULE}).
 */
@Service
public class PitSignService {

    public static final String ISSUE = "ISSUE";
    public static final String CANCEL = "CANCEL";
    /**
     * PAY-P2-23: the built-in SoD rule "the issuer of a certificate signs it", WARN unless the tenant has a Core
     * SAME_ACTOR rule {@code pay.pit.declaration} → {@code pay.pit_sign.execute} (its enforcement then applies, BLOCK
     * refuses the signing). Decision PAY-P2C-12: Core seeds this pair as a system SoD rule (WARN, ACTIVE) for every
     * tenant; the tenant raises it to BLOCK or sets it INACTIVE on Core's SoD screen. No rule = WARN here.
     */
    public static final String SOD_RULE = "PAY_PIT_ISSUE_SIGN";
    /** Process type passed to Core's SAME_ACTOR check. */
    public static final String SOD_PROCESS = "pay.PIT_CERTIFICATE";

    /** {@code sodWarning}: the SoD rule(s) the signing broke at WARN level (issuer = signer, PAY-P2-23). */
    public record SignView(UUID id, UUID certificateId, String status, String provider, String providerRef,
            String xmlSha256, String signedSha256, UUID signedDocumentId, String signerSubject, Instant signedAt,
            String message, Instant createdAt, String sodWarning) {
    }

    public record TransmissionView(UUID id, UUID certificateId, UUID signId, String kind, String status,
            String gateway, String reference, String message, Instant sentAt, Instant answeredAt) {
    }

    /** The signing state of one certificate. */
    public record CertificateSignView(UUID certificateId, String number, String certificateStatus,
            String signatureStatus, boolean signerAvailable, boolean gatewayAvailable, List<SignView> signatures,
            List<TransmissionView> transmissions, List<String> notes) {
    }

    /** Latest signature / transmission per certificate of a legal entity. */
    public record OverviewRow(UUID certificateId, String signStatus, String signMessage, String transmissionKind,
            String transmissionStatus, String transmissionMessage) {
    }

    public record Overview(UUID legalEntityId, boolean signerAvailable, boolean gatewayAvailable,
            List<OverviewRow> rows) {
    }

    private final PitSignStore store;
    private final PitCertificateStore certificates;
    private final PitCertificateService certificateService;
    private final ObjectProvider<PitCertificateSigner> signer;
    private final ObjectProvider<TaxAuthorityGateway> gateway;
    private final ObjectProvider<Documents> documents;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final ObjectProvider<SegregationOfDuties> sod;
    /** PAY-P2-22 {@code [verify-legal]}: send the CANCEL notice of a replaced certificate before its replacement. */
    private final boolean cancelReplaced;

    PitSignService(PitSignStore store, PitCertificateStore certificates, PitCertificateService certificateService,
            ObjectProvider<PitCertificateSigner> signer, ObjectProvider<TaxAuthorityGateway> gateway,
            ObjectProvider<Documents> documents, ObjectProvider<LegalEntityProfiles> profiles,
            AuthorizationService authz, PayAccess access, ObjectProvider<SegregationOfDuties> sod,
            @org.springframework.beans.factory.annotation.Value("${yhrm.payroll.pit-sign.cancel-replaced:true}")
            boolean cancelReplaced) {
        this.cancelReplaced = cancelReplaced;
        this.sod = sod;
        this.store = store;
        this.certificates = certificates;
        this.certificateService = certificateService;
        this.signer = signer;
        this.gateway = gateway;
        this.documents = documents;
        this.profiles = profiles;
        this.authz = authz;
        this.access = access;
    }

    // ------------------------------------------------------------------------------------------------ reads

    @PayTransactional(readOnly = true)
    public CertificateSignView status(UUID certificateId) {
        return view(visible(certificateId, PayrollPermissions.PIT_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public Overview overview(UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.PIT_VIEW,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        Map<UUID, Sign> signs = store.signsOfLegalEntity(legalEntityId).stream()
                .collect(Collectors.toMap(Sign::certificateId, Function.identity(), (a, b) -> a));
        Map<UUID, Transmission> sent = store.transmissionsOfLegalEntity(legalEntityId).stream()
                .collect(Collectors.toMap(Transmission::certificateId, Function.identity(), (a, b) -> a));
        List<OverviewRow> rows = new java.util.ArrayList<>();
        java.util.Set<UUID> ids = new java.util.TreeSet<>(signs.keySet());
        ids.addAll(sent.keySet());
        for (UUID id : ids) {
            Certificate c = certificates.find(id, false).orElse(null);
            if (c == null || !access.employmentVisible(c.employmentId(), window(c))) {
                continue;
            }
            Sign s = signs.get(id);
            Transmission t = sent.get(id);
            rows.add(new OverviewRow(id, s == null ? null : s.status(), s == null ? null : s.message(),
                    t == null ? null : t.kind(), t == null ? null : t.status(), t == null ? null : t.message()));
        }
        return new Overview(legalEntityId, signer.getIfAvailable() != null, gateway.getIfAvailable() != null, rows);
    }

    /** The certificates of a legal entity's tax year to sign and send (PAY-P2-23: {@code pay.pit.view} suffices). */
    @PayTransactional(readOnly = true)
    public List<PitCertificateService.CertificateView> certificates(UUID legalEntityId, Integer taxYear) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.PIT_VIEW,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        return certificateService.listForSigning(legalEntityId, taxYear);
    }

    // ------------------------------------------------------------------------------------------------ signing

    /** Signs an ISSUED certificate (one PENDING or SIGNED request at a time). */
    @PayTransactional
    public CertificateSignView sign(UUID certificateId) {
        Certificate c = visible(certificateId, PayrollPermissions.PIT_SIGN, true);
        PitCertificateSigner s = signer.getIfAvailable();
        if (s == null) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "pit-sign-unavailable", "No signing service is configured");
        }
        if (!"ISSUED".equals(c.status())) {
            throw ApiException.conflict("certificate-not-issued", "Only an ISSUED certificate can be signed");
        }
        Optional<Sign> current = store.current(certificateId);
        if (current.isPresent()) {
            throw ApiException.conflict("SIGNED".equals(current.get().status()) ? "certificate-already-signed"
                    : "certificate-sign-pending", "The certificate is signed or being signed");
        }
        String sodWarning = segregation(c);
        PitCertificateService.Xml xml = certificateService.xmlOf(c);
        String sha = sha256(xml.xml());
        UUID signId = store.insertSign(certificateId, c.legalEntityId(), s.name(), sha, sodWarning);
        PitCertificateSigner.SignOutcome o;
        try {
            o = s.sign(new PitCertificateSigner.SignRequest(TenantContext.current().tenantId(), certificateId,
                    c.legalEntityId(), leTaxCode(c), xml.fileName(), xml.xml()));
        } catch (RuntimeException e) {
            o = new PitCertificateSigner.SignOutcome(PitCertificateSigner.FAILED, null, null, null, null,
                    "provider-error: " + e.getClass().getSimpleName());
        }
        apply(c, signId, xml.fileName(), o);
        return view(certificates.find(certificateId, false).orElseThrow());
    }

    /**
     * PAY-P2-23: the SoD between issuing ({@code pay.pit.declaration}) and signing ({@code pay.pit_sign.execute}) one
     * certificate. Another signer: nothing. The issuer signing: the tenant's Core SAME_ACTOR rules decide (BLOCK
     * refuses with 422 {@code sod-conflict}, WARN is recorded), without such a rule {@link #SOD_RULE} at WARN.
     *
     * @return the rule code(s) broken at WARN level, or null
     */
    private String segregation(Certificate c) {
        UUID me = TenantContext.current().userAccountId();
        UUID issuer = store.issuedBy(c.id()).orElse(null);
        if (me == null || !me.equals(issuer)) {
            return null;
        }
        SegregationOfDuties s = sod.getIfAvailable();
        SegregationOfDuties.SameActorCheck check = s == null ? null
                : s.checkSameActor(SOD_PROCESS, PayrollPermissions.PIT_DECLARATION, issuer, PayrollPermissions.PIT_SIGN,
                        me);
        if (check != null && check.blocked()) {
            List<String> codes = check.violations().stream().filter(r -> "BLOCK".equals(r.enforcement()))
                    .map(SegregationOfDuties.Rule::code).toList();
            throw ApiException.unprocessable("sod-conflict", "The user who issued the certificate may not sign it "
                    + "(segregation-of-duties rule(s) " + codes + ")", Map.of("rules", codes));
        }
        if (check != null && !check.violations().isEmpty()) {
            return String.join(",", check.violations().stream().map(SegregationOfDuties.Rule::code).toList());
        }
        return SOD_RULE;
    }

    /** Asks the provider again for a PENDING request. */
    @PayTransactional
    public CertificateSignView refreshSign(UUID signId) {
        Sign sg = store.sign(signId, true).orElseThrow(() -> ApiException.notFound("signature", signId));
        Certificate c = visible(sg.certificateId(), PayrollPermissions.PIT_SIGN, true);
        if (!PitCertificateSigner.PENDING.equals(sg.status())) {
            return view(c);
        }
        PitCertificateSigner s = signer.getIfAvailable();
        if (s == null) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "pit-sign-unavailable", "No signing service is configured");
        }
        apply(c, signId, fileName(c), s.status(TenantContext.current().tenantId(), sg.providerRef()));
        return view(certificates.find(c.id(), false).orElseThrow());
    }

    /** Gives up a PENDING request (e.g. the token holder declined); a new one can be started. */
    @PayTransactional
    public CertificateSignView cancelSign(UUID signId) {
        Sign sg = store.sign(signId, true).orElseThrow(() -> ApiException.notFound("signature", signId));
        Certificate c = visible(sg.certificateId(), PayrollPermissions.PIT_SIGN, true);
        if (!PitCertificateSigner.PENDING.equals(sg.status())) {
            throw ApiException.conflict("signature-not-pending", "Only a PENDING request can be cancelled");
        }
        store.updateSign(signId, "CANCELLED", null, null, null, null, null, "cancelled");
        return view(c);
    }

    private void apply(Certificate c, UUID signId, String fileName, PitCertificateSigner.SignOutcome o) {
        String state = o == null || o.state() == null ? PitCertificateSigner.FAILED : o.state();
        switch (state) {
            case PitCertificateSigner.SIGNED -> {
                if (o.signedXml() == null || o.signedXml().length == 0) {
                    store.updateSign(signId, PitCertificateSigner.FAILED, o.providerRef(), null, null, null, null,
                            "signed-xml-missing");
                    return;
                }
                UUID doc = storeSigned(c, fileName, o.signedXml());
                store.updateSign(signId, PitCertificateSigner.SIGNED, o.providerRef(), sha256(o.signedXml()), doc,
                        o.signerSubject(), o.signedAt() == null ? Instant.now() : o.signedAt(), o.message());
                store.markCertificateSigned(c.id());
            }
            case PitCertificateSigner.PENDING ->
                    store.updateSign(signId, PitCertificateSigner.PENDING, o.providerRef(), null, null, null, null,
                            o.message());
            default -> store.updateSign(signId, PitCertificateSigner.FAILED, o == null ? null : o.providerRef(), null,
                    null, null, null, o == null || o.message() == null ? "failed" : o.message());
        }
    }

    private UUID storeSigned(Certificate c, String fileName, byte[] signedXml) {
        Documents d = documents.getIfAvailable();
        if (d == null) {
            return null;
        }
        String name = fileName.endsWith(".xml") ? fileName.substring(0, fileName.length() - 4) + "_signed.xml"
                : fileName + "_signed.xml";
        return d.storeProduced(new Documents.Upload(PitDocuments.CERTIFICATE_DOC, c.id(), c.legalEntityId(),
                c.personId(), "Chứng từ khấu trừ thuế TNCN đã ký " + number(c), null, name, "application/xml",
                signedXml)).id();
    }

    // ------------------------------------------------------------------------------------------------ transmission

    /**
     * Sends the certificate to the tax authority: ISSUE for a signed ISSUED certificate, CANCEL for a CANCELLED one
     * whose ISSUE was accepted. One SENT or ACCEPTED transmission per certificate and kind.
     *
     * <p>PAY-P2-22 ({@code [verify-legal]}, {@code yhrm.payroll.pit-sign.cancel-replaced}, on by default): a
     * replacement's ISSUE is preceded by a CANCEL notice of the certificate it replaces when that one was accepted
     * (and not cancelled there yet); a REJECTED notice stops the replacement (answer the rejection first). A REPLACED
     * certificate can also be sent its CANCEL on its own. With the flag off a REPLACED certificate is never sent.
     */
    @PayTransactional
    public CertificateSignView transmit(UUID certificateId) {
        Certificate c = visible(certificateId, PayrollPermissions.PIT_SIGN, true);
        TaxAuthorityGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "tax-gateway-unavailable", "No tax authority connection is configured");
        }
        List<Transmission> earlier = store.transmissionsOf(certificateId);
        String kind;
        Sign signed = null;
        byte[] content = null;
        List<String> notes = new java.util.ArrayList<>();
        if ("ISSUED".equals(c.status())) {
            kind = ISSUE;
            signed = store.current(certificateId).filter(s -> PitCertificateSigner.SIGNED.equals(s.status()))
                    .orElseThrow(() -> ApiException.conflict("certificate-not-signed",
                            "Sign the certificate before sending it"));
            content = signedContent(signed);
        } else if ("CANCELLED".equals(c.status()) || cancelReplaced && "REPLACED".equals(c.status())) {
            kind = CANCEL;
            if (!accepted(earlier)) {
                throw ApiException.conflict("certificate-never-transmitted",
                        "The certificate was not accepted by the tax authority; there is nothing to cancel there");
            }
        } else {
            throw ApiException.conflict("certificate-not-transmittable",
                    "A replaced certificate is superseded by its replacement, which is sent instead");
        }
        String k = kind;
        if (earlier.stream().anyMatch(t -> k.equals(t.kind()) && !TaxAuthorityGateway.REJECTED.equals(t.status()))) {
            throw ApiException.conflict("certificate-already-transmitted", "The certificate was already sent");
        }
        if (ISSUE.equals(kind) && cancelReplaced && c.replacesId() != null) {
            // PAY-P2-22: the replaced certificate's CANCEL notice goes first
            Certificate replaced = certificates.find(c.replacesId(), true).orElse(null);
            if (replaced != null) {
                List<Transmission> sentBefore = store.transmissionsOf(replaced.id());
                boolean cancelOpen = sentBefore.stream().anyMatch(t -> CANCEL.equals(t.kind())
                        && !TaxAuthorityGateway.REJECTED.equals(t.status()));
                if (accepted(sentBefore) && !cancelOpen) {
                    String state = send(replaced, g, CANCEL, null, null, replaced.cancelReason() != null
                            ? replaced.cancelReason() : "Thay thế bởi chứng từ " + number(c));
                    notes.add("replaced-cancel: " + number(replaced) + " " + state);
                    if (TaxAuthorityGateway.REJECTED.equals(state)) {
                        notes.add("replacement-not-sent: the cancel notice of the replaced certificate was rejected");
                        return view(certificates.find(certificateId, false).orElseThrow(), notes);
                    }
                }
            }
        }
        send(c, g, kind, signed, content, CANCEL.equals(kind) ? (c.cancelReason() != null ? c.cancelReason()
                : "REPLACED".equals(c.status()) ? "Chứng từ đã được thay thế" : null) : null);
        return view(certificates.find(certificateId, false).orElseThrow(), notes);
    }

    private static boolean accepted(List<Transmission> sent) {
        return sent.stream().anyMatch(t -> ISSUE.equals(t.kind()) && TaxAuthorityGateway.ACCEPTED.equals(t.status()));
    }

    /** One transmission through the gateway, recorded; returns its state (SENT, ACCEPTED or REJECTED). */
    private String send(Certificate c, TaxAuthorityGateway g, String kind, Sign signed, byte[] content,
            String reason) {
        LegalEntityProfiles.Profile le = profile(c);
        TaxAuthorityGateway.TransmitOutcome o;
        try {
            o = g.transmit(new TaxAuthorityGateway.TransmitRequest(TenantContext.current().tenantId(), c.id(),
                    c.legalEntityId(), le == null ? null : le.taxCode(), le == null ? null : le.taxAuthorityCode(),
                    kind, number(c), content, reason));
        } catch (RuntimeException e) {
            o = new TaxAuthorityGateway.TransmitOutcome(TaxAuthorityGateway.REJECTED, null,
                    "gateway-error: " + e.getClass().getSimpleName());
        }
        String state = o == null || o.state() == null ? TaxAuthorityGateway.REJECTED : o.state();
        if (!List.of(TaxAuthorityGateway.SENT, TaxAuthorityGateway.ACCEPTED, TaxAuthorityGateway.REJECTED)
                .contains(state)) {
            state = TaxAuthorityGateway.REJECTED;
        }
        store.insertTransmission(c.id(), signed == null ? null : signed.id(), c.legalEntityId(), kind, state,
                g.name(), o == null ? null : o.reference(), o == null ? null : o.message());
        return state;
    }

    /** Asks the tax authority again for a SENT transmission. */
    @PayTransactional
    public CertificateSignView refreshTransmission(UUID transmissionId) {
        Transmission t = store.transmission(transmissionId, true)
                .orElseThrow(() -> ApiException.notFound("transmission", transmissionId));
        Certificate c = visible(t.certificateId(), PayrollPermissions.PIT_SIGN, false);
        if (!TaxAuthorityGateway.SENT.equals(t.status())) {
            return view(c);
        }
        TaxAuthorityGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "tax-gateway-unavailable", "No tax authority connection is configured");
        }
        TaxAuthorityGateway.TransmitOutcome o = g.status(TenantContext.current().tenantId(), t.reference());
        if (o != null && o.state() != null && !TaxAuthorityGateway.SENT.equals(o.state())) {
            store.answerTransmission(t.id(), TaxAuthorityGateway.ACCEPTED.equals(o.state())
                    ? TaxAuthorityGateway.ACCEPTED : TaxAuthorityGateway.REJECTED, o.message());
        }
        return view(c);
    }

    private byte[] signedContent(Sign s) {
        Documents d = documents.getIfAvailable();
        if (s.signedDocumentId() == null || d == null) {
            throw ApiException.conflict("signed-xml-missing", "The signed XML is not stored; sign again");
        }
        Documents.DocumentView v = d.find(s.signedDocumentId())
                .orElseThrow(() -> ApiException.conflict("signed-xml-missing", "The signed XML is not stored"));
        return d.content(v.id(), v.currentVersionNo());
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** PAY-P2-23: signing and sending need {@code pay.pit_sign.execute} and the view of the certificate. */
    private Certificate visible(UUID id, String permission, boolean lock) {
        Certificate c = certificates.find(id, lock).orElseThrow(() -> ApiException.notFound("PIT certificate", id));
        AuthorizationTarget le = new AuthorizationTarget.LegalEntity(c.legalEntityId());
        if (!authz.can(permission, le) || !authz.can(PayrollPermissions.PIT_VIEW, le)
                || !access.employmentVisible(c.employmentId(), window(c))) {
            throw ApiException.notFound("PIT certificate", id);
        }
        return c;
    }

    private static PayAccess.Window window(Certificate c) {
        return new PayAccess.Window(c.fromMonth(), c.toMonth() == null ? null : c.toMonth().plusMonths(1));
    }

    private CertificateSignView view(Certificate c) {
        return view(c, List.of());
    }

    private CertificateSignView view(Certificate c, List<String> notes) {
        List<SignView> signs = store.signsOf(c.id()).stream().map(s -> new SignView(s.id(), s.certificateId(),
                s.status(), s.provider(), s.providerRef(), s.xmlSha256(), s.signedSha256(), s.signedDocumentId(),
                s.signerSubject(), s.signedAt(), s.message(), s.createdAt(), s.sodWarning())).toList();
        List<TransmissionView> sent = store.transmissionsOf(c.id()).stream().map(t -> new TransmissionView(t.id(),
                t.certificateId(), t.signId(), t.kind(), t.status(), t.gateway(), t.reference(), t.message(),
                t.sentAt(), t.answeredAt())).toList();
        return new CertificateSignView(c.id(), number(c), c.status(), c.signatureStatus(),
                signer.getIfAvailable() != null, gateway.getIfAvailable() != null, signs, sent, notes);
    }

    private static String number(Certificate c) {
        return c.symbol() + " " + String.format("%07d", c.certNo());
    }

    private static String fileName(Certificate c) {
        return "CTTNCN_" + c.symbol().replaceAll("[^A-Za-z0-9-]", "-") + "_" + String.format("%07d", c.certNo())
                + ".xml";
    }

    private LegalEntityProfiles.Profile profile(Certificate c) {
        LegalEntityProfiles p = profiles.getIfAvailable();
        return p == null ? null : p.asOf(c.legalEntityId(), c.issueDate()).orElse(null);
    }

    private String leTaxCode(Certificate c) {
        LegalEntityProfiles.Profile p = profile(c);
        return p == null ? null : p.taxCode();
    }

    static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
