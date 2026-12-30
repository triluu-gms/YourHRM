package vn.yourhrm.payroll.internal.web.pitretro;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pitretro.PitRetroService;
import vn.yourhrm.payroll.internal.application.pitretro.PitRetroService.Report;
import vn.yourhrm.payroll.internal.application.pitretro.PitRetroService.SettingsView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** How retro pay is taxed per legal entity and the origin-month recalculations (BR-PAY-064). Amounts in VND. */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/pit/retro")
class PitRetroController {

    private final PitRetroService service;

    PitRetroController(PitRetroService service) {
        this.service = service;
    }

    @GetMapping("/settings")
    @RequiresPermission(PayrollPermissions.PIT_RETRO)
    public SettingsView settings(@RequestParam UUID legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfMonth) {
        return service.settings(legalEntityId, asOfMonth);
    }

    @PostMapping("/settings")
    @RequiresPermission(PayrollPermissions.PIT_RETRO)
    public SettingsView set(@RequestBody PitRetroService.SettingRequest req) {
        return service.set(req);
    }

    @GetMapping("/recalculations")
    @RequiresPermission(PayrollPermissions.PIT_VIEW)
    public Report report(@RequestParam UUID legalEntityId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromMonth,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toMonth) {
        return service.report(legalEntityId, fromMonth, toMonth);
    }
}
