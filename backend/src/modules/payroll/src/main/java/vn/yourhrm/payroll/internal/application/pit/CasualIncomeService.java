package vn.yourhrm.payroll.internal.application.pit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.pit.CasualWithholding;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Sealed;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Subject;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore.Commitment;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore.Payee;
import vn.yourhrm.payroll.internal.infra.pit.CasualStore.Payment;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Casual income (BR-PAY-054, US-PAY-075): the register of casual payees (non-employees, service contracts, labour
 * contracts under 3 months) with their P3 identifiers encrypted under the payee's own key (subject CASUAL_PAYEE), and
 * their payments with the 10% / 20% withholding decided by {@link CasualWithholding}: the commitment check uses the
 * payee's VALID 08/CK-TNCN of the tax year; when the payments of the year pass the annual threshold the commitment
 * becomes EXCEEDED and the payment is withheld. A payment is DRAFT (recalculated on every change), APPROVED
 * (recalculated once more, then frozen), PAID or CANCELLED; approved and paid payments are what the PIT filings and
 * the bank file read. Payees are tenant-wide ({@code pay.pit.view} / {@code pay.pit.update}); payments are scoped by
 * the paying legal entity. Views carry only the last four characters of the P3 values.
 */
@Service
public class CasualIncomeService {

    public record PayeeRequest(String fullName, String idDocType, String nationalId, String taxCode,
            String residency, String address, String email, String bankCode, String accountNo, UUID hrPersonId,
            String status, Integer version) {
    }

    public record PayeeView(UUID id, String fullName, String idDocType, String nationalIdLast4, String taxCodeLast4,
            boolean hasTaxCode, String residency, String address, String email, String bankCode,
            String accountNoLast4, UUID hrPersonId, String status, int version) {
    }

    public record PaymentRequest(UUID casualPayeeId, UUID legalEntityId, LocalDate paymentDate, String contractRef,
            String description, BigDecimal grossAmount, UUID costCentreId, Integer version) {
    }

    public record PaymentView(UUID id, UUID casualPayeeId, String payeeName, UUID legalEntityId,
            LocalDate paymentDate, LocalDate taxMonth, String contractRef, String description,
            BigDecimal grossAmount, String withholdingMethod, BigDecimal withholdingRate, BigDecimal pitAmount,
            BigDecimal netAmount, UUID commitmentId, String status, Instant approvedAt, int version,
            List<String> warnings) {
    }

    private final CasualStore store;
    private final PayPiiCipher cipher;
    private final PitCommitmentService commitments;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;

    CasualIncomeService(CasualStore store, PayPiiCipher cipher, PitCommitmentService commitments,
            AuthorizationService authz, ObjectProvider<LegalParameters> legal) {
        this.store = store;
        this.cipher = cipher;
        this.commitments = commitments;
        this.authz = authz;
        this.legal = legal;
    }

    // ------------------------------------------------------------------------------------------ payees

    @PayTransactional
    public PayeeView createPayee(PayeeRequest r) {
        UUID id = Ids.newId();
        Payee p = sealed(id, r, "ACTIVE", 0);
        if (p.nationalIdBidx() != null && store.payeeByNationalId(p.nationalIdBidx()).isPresent()) {
            throw ApiException.conflict("casual-payee-exists", "A casual payee with this identity document exists");
        }
        store.insertPayee(p);
        return view(store.payee(id).orElseThrow());
    }

    @PayTransactional
    public PayeeView updatePayee(UUID id, PayeeRequest r) {
        Payee cur = store.payee(id).orElseThrow(() -> ApiException.notFound("casual payee", id));
        if ("ANONYMISED".equals(cur.status())) {
            throw ApiException.conflict("casual-payee-anonymised", "An anonymised payee cannot be changed");
        }
        int version = r.version() == null ? cur.version() : r.version();
        String status = r.status() == null ? cur.status() : upper(r.status());
        if (!List.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        Payee p = sealed(id, r, status, version);
        Optional<Payee> same = p.nationalIdBidx() == null ? Optional.empty()
                : store.payeeByNationalId(p.nationalIdBidx());
        if (same.isPresent() && !same.get().id().equals(id)) {
            throw ApiException.conflict("casual-payee-exists", "A casual payee with this identity document exists");
        }
        if (!store.updatePayee(p)) {
            throw ApiException.conflict("version-conflict", "The payee was changed by someone else");
        }
        return view(store.payee(id).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public PayeeView payee(UUID id) {
        return view(store.payee(id).orElseThrow(() -> ApiException.notFound("casual payee", id)));
    }

    /** By name (contains) or an exact identity document / tax code number. */
    @PayTransactional(readOnly = true)
    public List<PayeeView> payees(String name, String idNumber, String status) {
        byte[] bidx = idNumber == null || idNumber.isBlank() ? null
                : cipher.blindIndex(TenantContext.current().tenantId(), idNumber);
        return store.payees(name == null || name.isBlank() ? null : name.strip(), bidx,
                status == null ? null : upper(status)).stream().map(CasualIncomeService::view).toList();
    }

    private Payee sealed(UUID id, PayeeRequest r, String status, int version) {
        if (r.fullName() == null || r.fullName().isBlank()) {
            throw ApiException.unprocessable("full-name-required", "The full name of the payee is required");
        }
        String residency = r.residency() == null ? "RESIDENT" : upper(r.residency());
        if (!List.of("RESIDENT", "NON_RESIDENT").contains(residency)) {
            throw ApiException.unprocessable("invalid-residency", "The residency is RESIDENT or NON_RESIDENT");
        }
        String doc = r.idDocType() == null ? null : upper(r.idDocType());
        if (doc != null && !List.of("CCCD", "PASSPORT").contains(doc)) {
            throw ApiException.unprocessable("invalid-id-doc-type", "The identity document is CCCD or PASSPORT");
        }
        if ((doc == null) != blank(r.nationalId())) {
            throw ApiException.unprocessable("id-doc-incomplete", "Give both the document type and its number");
        }
        String taxCode = blank(r.taxCode()) ? null : TaxCodes.normalise(r.taxCode());
        if (taxCode != null) {
            TaxCodes.problem(taxCode).ifPresent(code -> {
                throw ApiException.unprocessable(code, "The personal tax code is not valid (BR-PAY-061)");
            });
        }
        UUID tenant = TenantContext.current().tenantId();
        Subject s = Subject.casualPayee(tenant, id);
        Sealed nid = cipher.encrypt(s, "national_id", blank(r.nationalId()) ? null : r.nationalId().strip());
        Sealed tax = cipher.encrypt(s, "tax_code", taxCode);
        Sealed acc = cipher.encrypt(s, "account_no", blank(r.accountNo()) ? null : r.accountNo().strip());
        int keyVersion = nid != null ? nid.keyVersion() : tax != null ? tax.keyVersion()
                : acc != null ? acc.keyVersion() : 1;
        return new Payee(id, r.fullName().strip(), doc, nid == null ? null : nid.ciphertext(),
                cipher.blindIndex(tenant, blank(r.nationalId()) ? null : r.nationalId()),
                PayPiiCipher.last4(blank(r.nationalId()) ? null : r.nationalId()),
                tax == null ? null : tax.ciphertext(), cipher.blindIndex(tenant, taxCode), PayPiiCipher.last4(taxCode),
                residency, r.address(), r.email(), r.bankCode(), acc == null ? null : acc.ciphertext(),
                cipher.blindIndex(tenant, blank(r.accountNo()) ? null : r.accountNo()),
                PayPiiCipher.last4(blank(r.accountNo()) ? null : r.accountNo()), keyVersion, r.hrPersonId(), status,
                version);
    }

    /** The decrypted tax code of a payee (certificates, 05/KK), {@code null} when none. Callers audit the read. */
    public String taxCodeOf(Payee p) {
        return p.taxCodeEnc() == null ? null : cipher.decrypt(Subject.casualPayee(TenantContext.current().tenantId(),
                p.id()), "tax_code", p.taxCodeEnc(), p.keyVersion());
    }

    // ------------------------------------------------------------------------------------------ payments

    @PayTransactional
    public PaymentView createPayment(PaymentRequest r) {
        scope(r.legalEntityId(), PayrollPermissions.PIT_UPDATE);
        Payee payee = activePayee(r.casualPayeeId());
        if (r.paymentDate() == null) {
            throw ApiException.unprocessable("payment-date-required", "The payment date is required");
        }
        List<String> warnings = new ArrayList<>();
        UUID id = Ids.newId();
        Payment p = decide(false, new Payment(id, payee.id(), r.legalEntityId(), null, r.paymentDate(),
                r.paymentDate().withDayOfMonth(1), r.contractRef(), r.description(), r.grossAmount(), null, null,
                null, null, null, r.costCentreId(), null, "DRAFT", null, null, null, null, 0), payee, warnings);
        store.insertPayment(p);
        return view(store.payment(id).orElseThrow(), payee, warnings);
    }

    @PayTransactional
    public PaymentView updatePayment(UUID id, PaymentRequest r) {
        Payment cur = payment(id, PayrollPermissions.PIT_UPDATE);
        draft(cur);
        Payee payee = activePayee(cur.casualPayeeId());
        LocalDate date = r.paymentDate() == null ? cur.paymentDate() : r.paymentDate();
        List<String> warnings = new ArrayList<>();
        Payment p = decide(false, new Payment(id, cur.casualPayeeId(), cur.legalEntityId(), cur.runId(), date,
                date.withDayOfMonth(1), r.contractRef() == null ? cur.contractRef() : r.contractRef(),
                r.description() == null ? cur.description() : r.description(),
                r.grossAmount() == null ? cur.grossAmount() : r.grossAmount(), null, null, null, null, null,
                r.costCentreId() == null ? cur.costCentreId() : r.costCentreId(), null, "DRAFT", null, null, null,
                null, r.version() == null ? cur.version() : r.version()), payee, warnings);
        if (!store.updatePayment(p)) {
            throw ApiException.conflict("version-conflict", "The payment was changed by someone else");
        }
        return view(store.payment(id).orElseThrow(), payee, warnings);
    }

    /** Recalculates the withholding with the commitment as it stands now, then freezes the payment. */
    @PayTransactional
    public PaymentView approve(UUID id, Integer version) {
        Payment cur = payment(id, PayrollPermissions.PIT_UPDATE);
        draft(cur);
        Payee payee = activePayee(cur.casualPayeeId());
        List<String> warnings = new ArrayList<>();
        Payment d = decide(true, cur, payee, warnings);
        Payment p = new Payment(id, d.casualPayeeId(), d.legalEntityId(), d.runId(), d.paymentDate(), d.taxMonth(),
                d.contractRef(), d.description(), d.grossAmount(), d.withholdingMethod(), d.withholdingRate(),
                d.pitAmount(), d.netAmount(), d.commitmentId(), d.costCentreId(), d.legalPackVersion(), "APPROVED",
                Instant.now(), TenantContext.current().userAccountId(), null, d.createdBy(),
                version == null ? cur.version() : version);
        if (!store.updatePayment(p)) {
            throw ApiException.conflict("version-conflict", "The payment was changed by someone else");
        }
        return view(store.payment(id).orElseThrow(), payee, warnings);
    }

    @PayTransactional
    public PaymentView markPaid(UUID id, Integer version) {
        Payment cur = payment(id, PayrollPermissions.PIT_UPDATE);
        if (!"APPROVED".equals(cur.status())) {
            throw ApiException.conflict("payment-not-approved", "Only an APPROVED payment can be marked paid");
        }
        return transition(cur, "PAID", version);
    }

    @PayTransactional
    public PaymentView cancel(UUID id, Integer version) {
        Payment cur = payment(id, PayrollPermissions.PIT_UPDATE);
        if (!List.of("DRAFT", "APPROVED").contains(cur.status())) {
            throw ApiException.conflict("payment-not-cancellable", "A paid payment cannot be cancelled");
        }
        return transition(cur, "CANCELLED", version);
    }

    @PayTransactional(readOnly = true)
    public List<PaymentView> payments(UUID payeeId, UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth) {
        if (legalEntityId != null) {
            scope(legalEntityId, PayrollPermissions.PIT_VIEW);
        }
        return store.payments(payeeId, legalEntityId, fromMonth == null ? null : fromMonth.withDayOfMonth(1),
                        toMonth == null ? null : toMonth.withDayOfMonth(1).plusMonths(1)).stream()
                .filter(p -> authz.can(PayrollPermissions.PIT_VIEW,
                        new AuthorizationTarget.LegalEntity(p.legalEntityId())))
                .map(p -> view(p, store.payee(p.casualPayeeId()).orElse(null), List.of())).toList();
    }

    private PaymentView transition(Payment cur, String status, Integer version) {
        Payment p = new Payment(cur.id(), cur.casualPayeeId(), cur.legalEntityId(), cur.runId(), cur.paymentDate(),
                cur.taxMonth(), cur.contractRef(), cur.description(), cur.grossAmount(), cur.withholdingMethod(),
                cur.withholdingRate(), cur.pitAmount(), cur.netAmount(), cur.commitmentId(), cur.costCentreId(),
                cur.legalPackVersion(), status, cur.approvedAt(), cur.approvedBy(),
                "PAID".equals(status) ? Instant.now() : cur.paidAt(), cur.createdBy(),
                version == null ? cur.version() : version);
        if (!store.updatePayment(p)) {
            throw ApiException.conflict("version-conflict", "The payment was changed by someone else");
        }
        return view(store.payment(cur.id()).orElseThrow(), store.payee(cur.casualPayeeId()).orElse(null), List.of());
    }

    /**
     * The withholding of a payment (US-PAY-075/076). When the payee's payments of the year (not cancelled, this one
     * included) pass the annual threshold the payment is withheld; on approval the commitment becomes EXCEEDED.
     */
    private Payment decide(boolean approving, Payment p, Payee payee, List<String> warnings) {
        if (p.grossAmount() == null || p.grossAmount().signum() <= 0) {
            throw ApiException.unprocessable("gross-amount-required", "The gross amount is positive");
        }
        int year = p.taxMonth().getYear();
        LocalDate asOf = p.paymentDate();
        LegalParameters.Value rate = value(p.legalEntityId(), PayrollLegalKeys.PIT_CASUAL_RATE, asOf);
        LegalParameters.Value nonRes = value(p.legalEntityId(), PayrollLegalKeys.PIT_NON_RESIDENT_RATE, asOf);
        LegalParameters.Value threshold = value(p.legalEntityId(), PayrollLegalKeys.PIT_CASUAL_THRESHOLD, asOf);
        boolean nonResident = "NON_RESIDENT".equals(payee.residency());
        Optional<Commitment> c = nonResident ? Optional.empty() : store.validCommitment(null, payee.id(), year);
        boolean committed = c.isPresent();
        if (committed) {
            BigDecimal yearGross = store.yearGross(payee.id(), year, p.id()).add(p.grossAmount());
            if (yearGross.compareTo(commitments.threshold(p.legalEntityId(), year)) > 0) {
                if (approving) {
                    store.setCommitmentStatus(c.get().id(), "EXCEEDED", true);
                }
                warnings.add("commitment-exceeded: the payments of " + year + " pass the annual threshold; the"
                        + " payment is withheld and the commitment becomes EXCEEDED on approval");
                committed = false;
            } else if (yearGross.compareTo(c.get().estimatedIncome()) > 0) {
                warnings.add("commitment-estimate-exceeded: the payments of " + year + " pass the payee's estimate");
            }
        }
        CasualWithholding.Decision d = CasualWithholding.decide(p.grossAmount(), nonResident, committed,
                rate.asDecimal(), nonRes.asDecimal(), threshold.asDecimal());
        if (payee.taxCodeEnc() == null && d.pit().signum() > 0) {
            warnings.add(TaxCodes.MISSING + ": the payee has no tax code; no certificate can be issued");
        }
        return new Payment(p.id(), p.casualPayeeId(), p.legalEntityId(), p.runId(), p.paymentDate(), p.taxMonth(),
                p.contractRef(), p.description(), p.grossAmount(), d.method(), d.rate(), d.pit(),
                d.net(p.grossAmount()), "NONE_COMMITMENT".equals(d.method()) ? c.get().id() : null,
                p.costCentreId(), rate.packVersion(), p.status(), p.approvedAt(), p.approvedBy(), p.paidAt(),
                p.createdBy(), p.version());
    }

    private LegalParameters.Value value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return Optional.ofNullable(lp).flatMap(x -> x.value(key, new LegalParameters.Scope(le, null), asOf))
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing",
                        key + " is not defined on " + asOf));
    }

    private Payee activePayee(UUID id) {
        Payee p = store.payee(id).orElseThrow(() -> ApiException.notFound("casual payee", id));
        if (!"ACTIVE".equals(p.status())) {
            throw ApiException.conflict("casual-payee-inactive", "The casual payee is not active");
        }
        return p;
    }

    private Payment payment(UUID id, String permission) {
        Payment p = store.payment(id).orElseThrow(() -> ApiException.notFound("casual payment", id));
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(p.legalEntityId()))) {
            throw ApiException.notFound("casual payment", id);
        }
        return p;
    }

    private static void draft(Payment p) {
        if (!"DRAFT".equals(p.status())) {
            throw ApiException.conflict("payment-not-draft", "Only a DRAFT payment can be changed or approved");
        }
    }

    private void scope(UUID legalEntityId, String permission) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The paying legal entity is required");
        }
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String upper(String s) {
        return s.strip().toUpperCase(Locale.ROOT);
    }

    static PayeeView view(Payee p) {
        return new PayeeView(p.id(), p.fullName(), p.idDocType(), p.nationalIdLast4(), p.taxCodeLast4(),
                p.taxCodeEnc() != null, p.residency(), p.address(), p.email(), p.bankCode(), p.accountNoLast4(),
                p.hrPersonId(), p.status(), p.version());
    }

    static PaymentView view(Payment p, Payee payee, List<String> warnings) {
        return new PaymentView(p.id(), p.casualPayeeId(), payee == null ? null : payee.fullName(), p.legalEntityId(),
                p.paymentDate(), p.taxMonth(), p.contractRef(), p.description(), p.grossAmount(),
                p.withholdingMethod(), p.withholdingRate(), p.pitAmount(), p.netAmount(), p.commitmentId(),
                p.status(), p.approvedAt(), p.version(), List.copyOf(warnings));
    }
}
