package vn.yourhrm.payroll.internal.web.i18n;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.internal.application.i18n.PayrollLabels;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/** The vi/en labels of payroll (US-PAY-114, NFR-PAY-011). */
@Baseline("reference data: the vi/en payroll labels every screen shows")
@RestController
@RequestMapping("/api/v1/payroll/labels")
class PayrollLabelController {

    record LabelsView(String lang, Map<String, String> labels) {
    }

    private final PayrollLabels labels;

    PayrollLabelController(PayrollLabels labels) {
        this.labels = labels;
    }

    @GetMapping
    @PublicEndpoint(reason = "Static UI labels of payroll, no tenant data")
    public LabelsView labels(@RequestParam(required = false) String lang) {
        String l = labels.language(lang);
        return new LabelsView(l, PayrollLabels.all(l));
    }
}
