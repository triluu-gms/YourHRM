package vn.yourhrm.people.internal.infra.documents;

import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.documents.DocumentSigning;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.esign.ESignatureProvider;

/**
 * {@link DocumentSigning} over the platform e-signature port {@link ESignatureProvider} (BR-CORE-103, IN-25) that
 * Core's document e-signature also uses: one licensed provider per deployment (SaaS integration layer, Q-06). The
 * signer's role (EMPLOYEE / EMPLOYER, BR-PPL-134) stays on People's envelope; the provider gets order, name and e-mail.
 * Without a provider bean every call answers 503 {@code esign-unavailable}, as before.
 */
@Component
class PlatformDocumentSigning implements DocumentSigning {

    private final ObjectProvider<ESignatureProvider> provider;

    PlatformDocumentSigning(ObjectProvider<ESignatureProvider> provider) {
        this.provider = provider;
    }

    private ESignatureProvider provider() {
        ESignatureProvider p = provider.getIfAvailable();
        if (p == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "esign-unavailable",
                    "No e-signature provider is connected for this tenant");
        }
        return p;
    }

    @Override
    public String code() {
        return provider().code();
    }

    @Override
    public String send(SendRequest r) {
        return provider().send(new ESignatureProvider.SendRequest(r.tenantId(), r.requestId(), r.title(),
                r.fileName(), r.pdf(), r.signers().stream()
                        .map(s -> new ESignatureProvider.Signer(s.order(), s.name(), s.email())).toList(),
                r.message()));
    }

    @Override
    public Status status(UUID tenantId, String providerRef) {
        ESignatureProvider.Status s = provider().status(tenantId, providerRef);
        return new Status(s.state(), s.signers() == null ? java.util.List.of() : s.signers().stream()
                .map(x -> new SignerStatus(x.email(), x.status(), x.signedAt(), x.declineReason())).toList(),
                s.reason());
    }

    @Override
    public SignedDocument fetchSigned(UUID tenantId, String providerRef) {
        ESignatureProvider.SignedDocument d = provider().fetchSigned(tenantId, providerRef);
        return new SignedDocument(d.fileName(), d.pdf(), d.certificates(), d.auditTrail());
    }

    @Override
    public void cancel(UUID tenantId, String providerRef) {
        provider().cancel(tenantId, providerRef);
    }
}
