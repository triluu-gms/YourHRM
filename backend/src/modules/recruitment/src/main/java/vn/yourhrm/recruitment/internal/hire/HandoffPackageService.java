package vn.yourhrm.recruitment.internal.hire;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.recruitment.api.HireHandoffs;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.AcceptedOffer;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.CandidateFacts;
import vn.yourhrm.recruitment.internal.hire.HandoffStore.Handoff;
import vn.yourhrm.recruitment.internal.hire.PreboardingService.ItemRow;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.privacy.CandidateCipher;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The hand-off pull API (D7, P1/P4/P5): builds the P3/P2 package of a live hand-off from the candidate profile, the
 * verified pre-boarding items, the accepted offer, the documents and the consent references. With no user bound
 * (People's consumer, service identity) the tenant binding is the authority; with a user the caller needs
 * {@code rec.hire.handoff_pull} on the hand-off's org unit, else the hand-off reads as unknown. Every pull is audited
 * ({@code HANDOFF_PULL}, never the values).
 */
@Service
class HandoffPackageService implements HireHandoffs {

    private static final Logger log = LoggerFactory.getLogger(HandoffPackageService.class);

    private final RecDb db;
    private final HandoffStore store;
    private final ApplicationLifecycle applications;
    private final PreboardingService preboarding;
    private final CandidateCipher cipher;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    HandoffPackageService(RecDb db, HandoffStore store, ApplicationLifecycle applications,
            PreboardingService preboarding, CandidateCipher cipher, AuthorizationService authz, AuditLog audit,
            BusinessClock clock) {
        this.db = db;
        this.store = store;
        this.applications = applications;
        this.preboarding = preboarding;
        this.cipher = cipher;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    @RecTransactional
    public Optional<HandoffPackage> pull(UUID hireId) {
        Optional<Handoff> found = store.get(hireId);
        if (found.isEmpty() || !List.of("PENDING", "ACCEPTED").contains(found.get().peopleStatus())) {
            return Optional.empty();
        }
        Handoff h = found.get();
        if (TenantContext.current().userAccountId() != null && !authz.can(RecruitmentPermissions.HIRE_HANDOFF_PULL,
                h.orgUnitId() == null ? AuthorizationTarget.tenant() : new AuthorizationTarget.OrgUnit(h.orgUnitId()))) {
            return Optional.empty();
        }
        CandidateFacts c = applications.candidate(h.candidateId()).orElseThrow();
        if ("ANONYMISED".equals(c.status())) {
            throw new ApiException(org.springframework.http.HttpStatus.GONE, "candidate-shredded",
                    "The candidate's personal data was erased");
        }
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        List<DocumentRef> documents = new ArrayList<>();
        for (ItemRow item : preboarding.items(h.applicationId())) {
            if ("VERIFIED".equals(item.status()) && item.valueEnc() != null) {
                values.put(item.itemTypeCode(), preboarding.decrypt(h.candidateId(), item));
            }
            if (item.documentId() != null) {
                documents.add(new DocumentRef(item.documentId(), "PREBOARDING", item.itemTypeCode(), item.status(),
                        item.sensitive()));
            }
        }
        documents.addAll(candidateFiles(h.candidateId()));
        AcceptedOffer o = applications.acceptedOffer(h.applicationId()).orElse(null);
        if (o != null && o.signedDocumentId() != null) {
            documents.add(new DocumentRef(o.signedDocumentId(), "SIGNED_OFFER", null, "VERIFIED", false));
        } else if (o != null && o.offerLetterDocumentId() != null) {
            documents.add(new DocumentRef(o.offerLetterDocumentId(), "OFFER_LETTER", null, "SENT", false));
        }

        Map<String, String> idDoc = values.containsKey("CCCD") ? values.get("CCCD") : values.get("PASSPORT");
        String idDocType = values.containsKey("CCCD") ? "CCCD" : values.containsKey("PASSPORT") ? "PASSPORT"
                : c.idDocType();
        String idDocNumber = idDoc != null ? idDoc.get("value") : candidateValue(c, "id_doc_enc", c.idDocEnc());
        PersonP3 person = new PersonP3(candidateValue(c, "email_enc", c.emailEnc()),
                candidateValue(c, "phone_enc", c.phoneEnc()), candidateValue(c, "address_enc", c.addressEnc()),
                idDocType, idDocNumber, value(values, "PERMANENT_ADDRESS"));
        Statutory statutory = new Statutory(value(values, "TAX_CODE"), value(values, "SI_NUMBER"),
                value(values, "DEPENDANTS"));
        Map<String, String> bankValues = values.get("BANK_ACCOUNT");
        Bank bank = bankValues == null ? null : new Bank(bankValues.get("bankCode"), bankValues.get("branchName"),
                bankValues.get("value"), bankValues.get("holderName"));
        Compensation compensation = o == null ? null : new Compensation(o.salaryBasis(), o.baseSalaryAmount(),
                o.agreedNetAmount(), o.currencyCode(), o.probationPct(), o.allowancesJson(), o.bonusTermsJson(),
                o.outOfBand(), o.simLegalPackId(), o.simOverrideVersion(), o.startDate());

        audit.record(new BusinessAction("HANDOFF_PULL", "rec", "hire_handoff", hireId, h.legalEntityId(),
                Map.of("groups", String.join(",", HireService.PULL_GROUPS), "serviceIdentity",
                        String.valueOf(TenantContext.current().userAccountId() == null))));
        return Optional.of(new HandoffPackage(hireId, 1, h.handoffType(), h.applicationId(), h.candidateId(),
                h.offerId(), h.offerVersion(), person, statutory, bank, compensation, List.copyOf(documents),
                consents(h.candidateId()), clock.now()));
    }

    private List<DocumentRef> candidateFiles(UUID candidateId) {
        return db.jdbc().sql("""
                        select document_id, file_type, is_sensitive from rec.candidate_file
                         where tenant_id = :t and candidate_id = :c and file_type <> 'CV' order by uploaded_at
                        """).param("t", tenant()).param("c", candidateId)
                .query((rs, n) -> new DocumentRef(rs.getObject(1, UUID.class), rs.getString(2), null, "UPLOADED",
                        rs.getBoolean(3))).list();
    }

    private List<ConsentRef> consents(UUID candidateId) {
        return db.jdbc().sql("""
                        select id, purpose_code, consent_record_id, legal_basis_code, cached_status
                          from rec.candidate_consent_ref where tenant_id = :t and candidate_id = :c order by created_at
                        """).param("t", tenant()).param("c", candidateId)
                .query((rs, n) -> new ConsentRef(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5))).list();
    }

    /**
     * REC-INTEGRATE: the candidate profile's P3 columns are written by Dev2's candidate slice. Assumed sealing: the
     * {@link CandidateCipher} with column {@code candidate.<column>} and the row's {@code subject_key_version}. A value
     * sealed otherwise is left out of the package (People asks HR), never guessed.
     */
    private String candidateValue(CandidateFacts c, String column, byte[] sealed) {
        if (sealed == null) {
            return null;
        }
        try {
            return cipher.decrypt(tenant(), c.id(), "candidate." + column, sealed, c.subjectKeyVersion());
        } catch (RuntimeException e) {
            log.warn("candidate {} {} not readable for the hand-off package: {}", c.id(), column,
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private static String value(Map<String, Map<String, String>> values, String code) {
        Map<String, String> v = values.get(code);
        return v == null ? null : v.get("value");
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
