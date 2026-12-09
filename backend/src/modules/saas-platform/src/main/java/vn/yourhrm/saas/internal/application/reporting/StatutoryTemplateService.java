package vn.yourhrm.saas.internal.application.reporting;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.validation.Schema;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.api.StatutoryTemplates;
import vn.yourhrm.saas.internal.domain.reporting.TemplateFieldRules;
import vn.yourhrm.saas.internal.domain.reporting.XsdValidator;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.reporting.StatutoryTemplateStore;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows.TemplateRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Runtime side of the statutory templates (BR-SAAS-052 / 062, US-SAAS-050 / 051): the PUBLISHED version in force for
 * a reporting period, XSD validation of a module's XML before it is downloaded (every error with its element and
 * line), and the filling of XLSX / PDF / CSV forms from the field mapping with a per-field error report. Compiled
 * schemas are cached by version id (a published version never changes).
 */
@Service
public class StatutoryTemplateService implements StatutoryTemplates {

    private final StatutoryTemplateStore store;
    private final Map<UUID, Schema> schemas = new ConcurrentHashMap<>();

    StatutoryTemplateService(StatutoryTemplateStore store) {
        this.store = store;
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<Template> resolve(String formCode, LocalDate periodDate) {
        return store.inForce(formCode, periodDate).map(StatutoryTemplateService::template);
    }

    @SaasTransactional(readOnly = true)
    public List<Template> published(String formCode) {
        return store.published(formCode).stream().map(StatutoryTemplateService::withoutXsd).toList();
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Validation validateXml(String formCode, LocalDate periodDate, byte[] xml) {
        Optional<TemplateRow> t = store.inForce(formCode, periodDate);
        if (t.isEmpty() || t.get().xsd() == null || t.get().xsd().isBlank()) {
            return new Validation(false, formCode, t.map(TemplateRow::templateVersion).orElse(null), List.of());
        }
        TemplateRow row = t.get();
        Schema schema = schemas.computeIfAbsent(row.id(), id -> XsdValidator.compile(row.xsd()));
        return new Validation(true, formCode, row.templateVersion(), XsdValidator.validate(schema, xml));
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Filled fill(String formCode, LocalDate periodDate, Map<String, Object> header,
            List<Map<String, Object>> rows, String lang) {
        TemplateRow t = store.inForce(formCode, periodDate).orElseThrow(() -> ApiException.unprocessable(
                "statutory-template-missing", "No published template of form " + formCode + " is in force on "
                        + periodDate));
        TableWriter.Format format = switch (t.outputFormat()) {
            case "XLSX" -> TableWriter.Format.XLSX;
            case "PDF" -> TableWriter.Format.PDF;
            case "CSV" -> TableWriter.Format.CSV;
            default -> throw ApiException.unprocessable("statutory-template-format", "Form " + formCode + " v"
                    + t.templateVersion() + " is " + t.outputFormat() + ": the owner module renders it and "
                    + "validates it with validateXml");
        };
        List<Problem> problems = TemplateFieldRules.checkValues(t.fields(), header, rows);
        if (!problems.isEmpty()) {
            throw ApiException.unprocessable("statutory-form-invalid", problems.size() + " field(s) of form "
                    + formCode + " v" + t.templateVersion() + " are invalid", Map.of("problems", problems,
                    "formCode", formCode, "version", t.templateVersion()));
        }
        boolean english = "en".equalsIgnoreCase(lang);
        List<String> title = new ArrayList<>();
        title.add((english ? t.titleEn() : t.titleVi()) + " (" + t.formCode() + " – " + t.templateVersion() + ")");
        List<Field> rowFields = new ArrayList<>();
        for (Field f : t.fields()) {
            if ("HEADER".equals(f.section())) {
                Object v = header == null ? null : header.get(f.key());
                title.add((english ? f.labelEn() : f.labelVi()) + ": " + (v == null ? "" : v));
            } else {
                rowFields.add(f);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TableWriter w = TableWriter.of(format, english, out)) {
            w.begin(title, rowFields.stream().map(f -> new TableWriter.Header(english ? f.labelEn() : f.labelVi(),
                    "NUMBER".equals(f.type()) ? ColumnType.DECIMAL : ColumnType.TEXT)).toList());
            for (Map<String, Object> r : rows == null ? List.<Map<String, Object>>of() : rows) {
                List<Object> values = new ArrayList<>();
                for (Field f : rowFields) {
                    Object v = r.get(f.key());
                    values.add("NUMBER".equals(f.type()) && v != null && !(v instanceof Number)
                            ? new java.math.BigDecimal(v.toString().strip()) : v);
                }
                w.row(values);
            }
            w.finish(out);
            String ext = w.extension();
            byte[] bytes = out.toByteArray();
            String sha = HexFormat.of().formatHex(ReportService.sha256().digest(bytes));
            return new Filled(formCode, t.templateVersion(), formCode + "_" + t.templateVersion()
                    .replaceAll("[^A-Za-z0-9._-]", "-") + "_" + periodDate + "." + ext, w.mediaType(), bytes, sha);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Template template(TemplateRow r) {
        return new Template(r.id(), r.formCode(), r.templateVersion(), r.ownerModule(), r.titleVi(), r.titleEn(),
                r.outputFormat(), r.validFrom(), r.validTo(), r.fields(), r.xsd() != null && !r.xsd().isBlank(),
                r.xsd(), r.contentSha256());
    }

    static Template withoutXsd(TemplateRow r) {
        Template t = template(r);
        return new Template(t.id(), t.formCode(), t.version(), t.ownerModule(), t.titleVi(), t.titleEn(),
                t.outputFormat(), t.validFrom(), t.validTo(), t.fields(), t.hasXsd(), null, t.contentSha256());
    }
}
