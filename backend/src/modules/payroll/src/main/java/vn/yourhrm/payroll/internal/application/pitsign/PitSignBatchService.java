package vn.yourhrm.payroll.internal.application.pitsign;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService.CertificateView;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService.CertificateSignView;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService.SignView;
import vn.yourhrm.payroll.internal.application.pitsign.PitSignService.TransmissionView;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The batch side of BR-PAY-059 Phase 2 (P2C): signs, refreshes and sends the certificates of one legal entity and
 * tax year in one action, instead of one click per certificate. Each certificate is its own step and transaction
 * through {@link PitSignService} (its permission, SoD and state rules apply unchanged); a step that fails is reported
 * with its error code and the batch goes on. Steps, in order:
 * <ol>
 * <li>{@code refresh}: asks the provider / tax authority again for PENDING signatures and SENT transmissions;</li>
 * <li>{@code sign}: ISSUED certificates without a PENDING or SIGNED request;</li>
 * <li>{@code transmit}: signed ISSUED certificates not sent yet (or whose last ISSUE was REJECTED), and CANCEL notices
 * of cancelled / replaced certificates the tax authority had accepted.</li>
 * </ol>
 * At most {@value #MAX} certificates per call (the rest is reported as {@code remaining}).
 */
@Service
public class PitSignBatchService {

    static final int MAX = 500;
    static final Set<String> ACTIONS = Set.of("refresh", "sign", "transmit");

    /** One certificate's step that did something or failed. */
    public record Item(UUID certificateId, String number, String action, String outcome, String error) {
    }

    /** {@code counts}: per action, done and failed. */
    public record BatchResult(UUID legalEntityId, Integer taxYear, int certificates, int remaining,
            Map<String, Integer> counts, List<Item> items) {
    }

    public record BatchRequest(UUID legalEntityId, Integer taxYear, List<String> actions) {
    }

    private final PitSignService service;

    PitSignBatchService(PitSignService service) {
        this.service = service;
    }

    public BatchResult run(BatchRequest r) {
        if (r == null || r.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required", "legalEntityId is required");
        }
        List<String> actions = r.actions() == null || r.actions().isEmpty() ? List.of("refresh", "sign", "transmit")
                : r.actions().stream().map(a -> a == null ? "" : a.strip().toLowerCase(java.util.Locale.ROOT))
                        .distinct().toList();
        if (!ACTIONS.containsAll(actions)) {
            throw ApiException.unprocessable("batch-action-invalid", "Actions are refresh, sign and transmit");
        }
        List<CertificateView> all = service.certificates(r.legalEntityId(), r.taxYear());
        List<CertificateView> page = all.size() > MAX ? all.subList(0, MAX) : all;
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<Item> items = new ArrayList<>();
        for (String action : List.of("refresh", "sign", "transmit")) {
            if (!actions.contains(action)) {
                continue;
            }
            for (CertificateView c : page) {
                CertificateSignView s;
                try {
                    s = service.status(c.id());
                } catch (ApiException e) {
                    continue;
                }
                switch (action) {
                    case "refresh" -> refresh(c, s, items, counts);
                    case "sign" -> {
                        if (signable(s)) {
                            step(c, action, items, counts, () -> service.sign(c.id()));
                        }
                    }
                    default -> {
                        if (transmittable(s)) {
                            step(c, action, items, counts, () -> service.transmit(c.id()));
                        }
                    }
                }
            }
        }
        return new BatchResult(r.legalEntityId(), r.taxYear(), page.size(), all.size() - page.size(), counts, items);
    }

    private void refresh(CertificateView c, CertificateSignView s, List<Item> items, Map<String, Integer> counts) {
        for (SignView sg : s.signatures()) {
            if (PitCertificateSigner.PENDING.equals(sg.status())) {
                step(c, "refresh", items, counts, () -> service.refreshSign(sg.id()));
            }
        }
        for (TransmissionView t : s.transmissions()) {
            if (TaxAuthorityGateway.SENT.equals(t.status())) {
                step(c, "refresh", items, counts, () -> service.refreshTransmission(t.id()));
            }
        }
    }

    /** ISSUED and no PENDING / SIGNED request (FAILED / CANCELLED ones can be retried). */
    static boolean signable(CertificateSignView s) {
        return "ISSUED".equals(s.certificateStatus()) && s.signatures().stream()
                .noneMatch(g -> PitCertificateSigner.PENDING.equals(g.status())
                        || PitCertificateSigner.SIGNED.equals(g.status()));
    }

    /** Signed ISSUED without a live ISSUE, or cancelled / replaced after an ACCEPTED ISSUE without a live CANCEL. */
    static boolean transmittable(CertificateSignView s) {
        if ("ISSUED".equals(s.certificateStatus())) {
            return s.signatures().stream().anyMatch(g -> PitCertificateSigner.SIGNED.equals(g.status()))
                    && !live(s, PitSignService.ISSUE);
        }
        if ("CANCELLED".equals(s.certificateStatus()) || "REPLACED".equals(s.certificateStatus())) {
            return s.transmissions().stream().anyMatch(t -> PitSignService.ISSUE.equals(t.kind())
                    && TaxAuthorityGateway.ACCEPTED.equals(t.status())) && !live(s, PitSignService.CANCEL);
        }
        return false;
    }

    private static boolean live(CertificateSignView s, String kind) {
        return s.transmissions().stream().anyMatch(t -> kind.equals(t.kind())
                && !TaxAuthorityGateway.REJECTED.equals(t.status()));
    }

    private interface Step {
        CertificateSignView run();
    }

    private static void step(CertificateView c, String action, List<Item> items, Map<String, Integer> counts,
            Step op) {
        try {
            CertificateSignView v = op.run();
            items.add(new Item(c.id(), c.number(), action, outcome(action, v), null));
            counts.merge(action + ".done", 1, Integer::sum);
        } catch (ApiException e) {
            items.add(new Item(c.id(), c.number(), action, "ERROR", e.code()));
            counts.merge(action + ".failed", 1, Integer::sum);
        }
    }

    private static String outcome(String action, CertificateSignView v) {
        if ("transmit".equals(action) && !v.transmissions().isEmpty()) {
            return v.transmissions().getFirst().status();
        }
        if (!v.signatures().isEmpty()) {
            return v.signatures().getFirst().status();
        }
        return v.signatureStatus();
    }
}
