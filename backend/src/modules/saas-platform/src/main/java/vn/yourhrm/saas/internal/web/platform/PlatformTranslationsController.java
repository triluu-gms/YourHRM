package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.i18n.TranslationBundleService;
import vn.yourhrm.saas.internal.application.i18n.TranslationBundleService.Bundle;
import vn.yourhrm.saas.internal.application.i18n.TranslationBundleService.ImportReport;
import vn.yourhrm.saas.internal.application.i18n.TranslationBundleService.ImportRequest;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Export / import of the backend translation bundles per module for the vi/en review (US-SAAS-056). */
@RestController
@RequestMapping("/api/v1/platform/i18n/bundles")
class PlatformTranslationsController {

    private final TranslationBundleService bundles;

    PlatformTranslationsController(TranslationBundleService bundles) {
        this.bundles = bundles;
    }

    @GetMapping("/{module}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public Bundle export(@PathVariable String module) {
        return OperatorCall.call(() -> bundles.export(module));
    }

    @PostMapping("/{module}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public ImportReport importBundle(@PathVariable String module, @RequestBody ImportRequest body) {
        return OperatorCall.call(() -> bundles.importBundle(module, body));
    }
}
