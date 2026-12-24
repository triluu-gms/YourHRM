package vn.yourhrm.payroll.internal.web.siretro;

import java.time.LocalDate;
import java.util.List;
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
import vn.yourhrm.payroll.internal.application.siretro.SiRetroService;
import vn.yourhrm.payroll.internal.application.siretro.SiRetroService.AdjustmentView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Retroactive SI adjustments with late-payment interest (BR-PAY-048): detection of restated past months, late
 * increases and manual corrections, confirmation onto a D02-LT month, dismissal. Amounts in VND.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/si-retro-adjustments")
class SiRetroController {

    private final SiRetroService service;

    SiRetroController(SiRetroService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public List<AdjustmentView> list(@RequestParam UUID legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate declarationMonth,
            @RequestParam(required = false) String status, @RequestParam(required = false) UUID employmentId) {
        return service.list(legalEntityId, declarationMonth, status, employmentId);
    }

    @GetMapping("/summary")
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public SiRetroService.Summary summary(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate declarationMonth) {
        return service.summary(legalEntityId, declarationMonth);
    }

    @PostMapping("/detect")
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public SiRetroService.DetectResult detect(@RequestBody SiRetroService.DetectRequest req) {
        return service.detect(req);
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public List<AdjustmentView> create(@RequestBody SiRetroService.CreateRequest req) {
        return service.create(req);
    }

    @PostMapping("/{id}/confirm")
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public AdjustmentView confirm(@PathVariable UUID id, @RequestBody SiRetroService.ConfirmRequest req) {
        return service.confirm(id, req);
    }

    @PostMapping("/{id}/dismiss")
    @RequiresPermission(PayrollPermissions.SI_RETRO)
    public AdjustmentView dismiss(@PathVariable UUID id, @RequestBody SiRetroService.DismissRequest req) {
        return service.dismiss(id, req);
    }
}
