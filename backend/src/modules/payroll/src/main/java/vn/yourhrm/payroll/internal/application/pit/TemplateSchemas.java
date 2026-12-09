package vn.yourhrm.payroll.internal.application.pit;

import java.time.LocalDate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.StatutoryTemplates;

/**
 * The XSD of a tax form from the SaaS statutory templates (BR-SAAS-052 / 062): when a PUBLISHED template of the form
 * is in force for the period AND carries the form version Payroll writes, its XSD wins over the legal-pack schema text
 * and the bundled schema, so a new official schema is applied without a release. Never validates against another
 * version: a template of a different version is ignored.
 */
@Component
class TemplateSchemas {

    private final ObjectProvider<StatutoryTemplates> templates;

    TemplateSchemas(ObjectProvider<StatutoryTemplates> templates) {
        this.templates = templates;
    }

    String xsd(String formCode, LocalDate period, String version, String fallback) {
        StatutoryTemplates t = templates.getIfAvailable();
        if (t == null || version == null || period == null) {
            return fallback;
        }
        return t.resolve(formCode, period).filter(x -> version.equals(x.version()) && x.hasXsd())
                .map(StatutoryTemplates.Template::xsd).orElse(fallback);
    }
}
