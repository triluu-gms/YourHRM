package vn.yourhrm.payroll.internal.web.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService.PresetRequest;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService.PresetResult;
import vn.yourhrm.payroll.internal.application.pit.PitSplitPreviewService;
import vn.yourhrm.payroll.internal.application.pit.PitSplitPreviewService.Preview;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Partially PIT-exempt allowances (BRD 04 BR-PAY-003, US-PAY-012): the preset components and a what-if split of a
 * component amount. Dates are ISO {@code yyyy-MM-dd}; amounts are decimal VND, never floating point on the server.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/components")
class PitExemptionController {

    private final ComponentPresetService presets;
    private final PitSplitPreviewService preview;

    PitExemptionController(ComponentPresetService presets, PitSplitPreviewService preview) {
        this.presets = presets;
        this.preview = preview;
    }

    /**
     * Creates the partially exempt allowances the tenant does not have yet (meal, uniform, housing; phone, fuel and
     * business travel with the company's cap amounts). Idempotent. The body is optional.
     */
    @PostMapping("/pit-exempt-presets")
    @RequiresPermission(PayrollPermissions.COMPONENT_UPDATE)
    public PresetResult createPresets(@RequestBody(required = false) PresetRequest req) {
        return presets.createMissing(req);
    }

    /**
     * The PIT split of {@code amount} of a component in the month of {@code date}: the ACTIVE version in force (or
     * {@code versionId}), its cap resolved through the Legal Parameter Service as of {@code date}, and the exempt
     * amount already used in the cap period ({@code usedInPeriod}: year to date for a YEAR cap, earlier runs of the
     * month for a MONTH cap). Housing needs {@code otherTaxableIncome}. Nothing is stored.
     */
    @GetMapping("/{id}/pit-split")
    @RequiresPermission(PayrollPermissions.COMPONENT_VIEW)
    public Preview split(@PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) BigDecimal amount,
            @RequestParam(required = false) BigDecimal usedInPeriod,
            @RequestParam(required = false) BigDecimal otherTaxableIncome,
            @RequestParam(required = false) UUID versionId,
            @RequestParam(required = false) UUID legalEntityId) {
        return preview.preview(id, versionId, date, amount, usedInPeriod, otherTaxableIncome, legalEntityId);
    }
}
