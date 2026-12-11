package vn.yourhrm.payroll.internal.web.golden;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollGoldenPack;
import vn.yourhrm.payroll.api.PayrollGoldenPack.Verification;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The golden-pack gate of a legal pack version (US-PAY-120, P17-02): run the payroll golden pack against draft legal
 * values, see the latest verification, and record the consultant's sign-off. The platform's LPS publish flow calls
 * {@link PayrollGoldenPack} in-process; these endpoints serve the consultant and tenant override drafts.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/golden-pack/verifications")
class GoldenPackController {

    /** A dated value of a draft parameter: in effect from {@code from} (null: from the beginning). */
    record DatedValue(LocalDate from, Object value) {
    }

    /** The draft legal pack: every parameter with its dated values; a key not listed is undefined in the draft. */
    record VerifyRequest(Long legalPackVersion, Map<String, List<DatedValue>> values) {
    }

    record SignoffRequest(String decision, String consultant, String note) {
    }

    private final PayrollGoldenPack golden;

    GoldenPackController(PayrollGoldenPack golden) {
        this.golden = golden;
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.GOLDEN_VERIFY)
    public Verification verify(@RequestBody VerifyRequest r) {
        if (r == null || r.legalPackVersion() == null || r.values() == null || r.values().isEmpty()) {
            throw ApiException.unprocessable("draft-required", "The legal pack version and its draft values are"
                    + " required");
        }
        Map<String, List<DatedValue>> values = Map.copyOf(r.values());
        return golden.verifyDraft(r.legalPackVersion(), (key, asOf) -> value(values.get(key), asOf));
    }

    @GetMapping("/{legalPackVersion}")
    @RequiresPermission(PayrollPermissions.GOLDEN_VERIFY)
    public Verification latest(@PathVariable long legalPackVersion) {
        return golden.latest(legalPackVersion).orElseThrow(() -> ApiException.notFound("golden verification of legal"
                + " pack version", legalPackVersion));
    }

    @PostMapping("/{legalPackVersion}/sign-off")
    @RequiresPermission(PayrollPermissions.GOLDEN_SIGNOFF)
    public Verification signOff(@PathVariable long legalPackVersion, @RequestBody SignoffRequest r) {
        return golden.signOff(legalPackVersion, r.decision(), r.consultant(), r.note());
    }

    /** The value in effect on {@code asOf}: the latest {@code from} on or before it. */
    static Optional<Object> value(List<DatedValue> dated, LocalDate asOf) {
        if (dated == null) {
            return Optional.empty();
        }
        return dated.stream().filter(d -> d != null && d.value() != null)
                .filter(d -> d.from() == null || !d.from().isAfter(asOf))
                .max(Comparator.comparing(d -> d.from() == null ? LocalDate.MIN : d.from()))
                .map(DatedValue::value);
    }
}
