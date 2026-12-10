package vn.yourhrm.saas.internal.application.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.StatutoryTemplates.Field;
import vn.yourhrm.saas.internal.domain.reporting.TemplateFieldRules;
import vn.yourhrm.saas.internal.domain.reporting.XsdValidator;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.reporting.StatutoryTemplateAuthoringStore;
import vn.yourhrm.saas.internal.infra.reporting.StatutoryTemplateAuthoringStore.Content;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows.TemplateRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Statutory template authoring in the operator back-office (BR-SAAS-052, US-SAAS-050), the same four-eyes flow as
 * the legal packs (P10): a legal author drafts a version of a state form (form code, version, validity, output
 * format, field mapping, XSD); a legal approver other than the author signs it off (APPROVED: the XSD must compile,
 * the mapping must be valid, an XML form must have an XSD); a legal publisher publishes it, which makes it the
 * version in force from {@code valid_from} without an application release. A PUBLISHED version starting on or after
 * the new one is SUPERSEDED; one starting before it is closed at the new {@code valid_from}. A published version can
 * be WITHDRAWN (it is then never served again).
 */
@Service
public class StatutoryTemplateAuthoringService {

    static final Set<String> FORMATS = Set.of("XML", "XLSX", "PDF", "CSV");
    static final Set<String> MODULES = Set.of("core", "hr", "att", "pay", "rec");

    public record Draft(String formCode, String templateVersion, String ownerModule, String titleVi, String titleEn,
            String outputFormat, LocalDate validFrom, LocalDate validTo, List<Field> fields, String xsd,
            Object legalReferences) {
    }

    /** {@code closed}: earlier versions closed at the new start; {@code superseded}: versions it replaced whole. */
    public record PublishResult(TemplateRow template, List<UUID> closed, List<UUID> superseded) {
    }

    private final StatutoryTemplateAuthoringStore store;

    StatutoryTemplateAuthoringService(StatutoryTemplateAuthoringStore store) {
        this.store = store;
    }

    @PlatformTransactional(readOnly = true)
    public List<TemplateRow> list(String formCode) {
        return store.list(formCode);
    }

    @PlatformTransactional(readOnly = true)
    public TemplateRow get(UUID id) {
        return require(id, false);
    }

    @PlatformTransactional
    public TemplateRow create(Draft d) {
        Content c = content(d);
        if (store.versionExists(c.formCode(), c.templateVersion())) {
            throw ApiException.conflict("template-version-exists", "Form " + c.formCode() + " already has version "
                    + c.templateVersion());
        }
        return store.find(store.insert(c, PlatformContext.operatorId()), false).orElseThrow();
    }

    @PlatformTransactional
    public TemplateRow update(UUID id, Draft d) {
        TemplateRow t = require(id, true);
        requireStatus(t, "DRAFT");
        Content c = content(d);
        if (!c.formCode().equals(t.formCode())) {
            throw ApiException.unprocessable("form-code-immutable", "The form code of a template cannot change");
        }
        if (!c.templateVersion().equals(t.templateVersion()) && store.versionExists(c.formCode(),
                c.templateVersion())) {
            throw ApiException.conflict("template-version-exists", "Form " + c.formCode() + " already has version "
                    + c.templateVersion());
        }
        store.update(id, c);
        return require(id, false);
    }

    @PlatformTransactional
    public void delete(UUID id) {
        requireStatus(require(id, true), "DRAFT");
        store.delete(id);
    }

    /** Sign-off by an approver other than the author; the XSD and the mapping must be usable. */
    @PlatformTransactional
    public TemplateRow approve(UUID id) {
        TemplateRow t = require(id, true);
        requireStatus(t, "DRAFT");
        UUID op = PlatformContext.operatorId();
        if (op.equals(t.createdBy())) {
            throw ApiException.unprocessable("four-eyes", "The author of a template cannot approve it");
        }
        if ("XML".equals(t.outputFormat()) && (t.xsd() == null || t.xsd().isBlank())) {
            throw ApiException.unprocessable("template-xsd-required", "An XML form needs its official XSD");
        }
        store.approve(id, op);
        return require(id, false);
    }

    /** Back to DRAFT from APPROVED (not yet published): the sign-off is void. */
    @PlatformTransactional
    public TemplateRow returnToDraft(UUID id) {
        requireStatus(require(id, true), "APPROVED");
        store.returnToDraft(id);
        return require(id, false);
    }

    @PlatformTransactional
    public PublishResult publish(UUID id) {
        TemplateRow t = require(id, true);
        requireStatus(t, "APPROVED");
        List<UUID> closed = new ArrayList<>();
        List<UUID> superseded = new ArrayList<>();
        for (TemplateRow p : store.publishedOverlapping(t.formCode(), t.validFrom(), t.validTo())) {
            if (!p.validFrom().isBefore(t.validFrom())) {
                if (t.validTo() != null && (p.validTo() == null || p.validTo().isAfter(t.validTo()))) {
                    throw ApiException.conflict("template-period-overlap", "Version " + p.templateVersion()
                            + " runs past " + t.validTo() + ": publish a version without an end date, or withdraw it");
                }
                store.setStatus(p.id(), "SUPERSEDED");
                superseded.add(p.id());
            } else {
                if (t.validTo() != null && (p.validTo() == null || p.validTo().isAfter(t.validTo()))) {
                    throw ApiException.conflict("template-period-overlap", "Version " + p.templateVersion()
                            + " would be split by a version with an end date; publish one without an end date");
                }
                store.close(p.id(), t.validFrom());
                closed.add(p.id());
            }
        }
        store.publish(id, PlatformContext.operatorId(), sha256(t));
        return new PublishResult(require(id, false), closed, superseded);
    }

    @PlatformTransactional
    public TemplateRow withdraw(UUID id) {
        TemplateRow t = require(id, true);
        if (!Set.of("PUBLISHED", "SUPERSEDED").contains(t.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a published or superseded template can be"
                    + " withdrawn (it is " + t.status() + ")");
        }
        store.setStatus(id, "WITHDRAWN");
        return require(id, false);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static Content content(Draft d) {
        List<String> problems = new ArrayList<>();
        if (d.formCode() == null || !d.formCode().matches("^[A-Z0-9][A-Z0-9_]*$")) {
            problems.add("formCode must be upper-case letters, digits and _ (e.g. 05_KK)");
        }
        if (d.templateVersion() == null || d.templateVersion().isBlank()) {
            problems.add("templateVersion is required");
        }
        if (d.ownerModule() == null || !MODULES.contains(d.ownerModule())) {
            problems.add("ownerModule must be one of " + MODULES);
        }
        if (d.titleVi() == null || d.titleVi().isBlank() || d.titleEn() == null || d.titleEn().isBlank()) {
            problems.add("titleVi and titleEn are required");
        }
        if (d.outputFormat() == null || !FORMATS.contains(d.outputFormat())) {
            problems.add("outputFormat must be one of " + FORMATS);
        }
        if (d.validFrom() == null) {
            problems.add("validFrom is required");
        } else if (d.validTo() != null && !d.validTo().isAfter(d.validFrom())) {
            problems.add("validTo must be after validFrom");
        }
        List<Field> fields = d.fields() == null ? List.of() : d.fields();
        problems.addAll(TemplateFieldRules.checkDefinitions(fields));
        if (d.xsd() != null && !d.xsd().isBlank()) {
            try {
                XsdValidator.compile(d.xsd());
            } catch (IllegalArgumentException e) {
                problems.add(e.getMessage());
            }
        }
        if (!problems.isEmpty()) {
            throw ApiException.unprocessable("invalid-template", String.join("; ", problems),
                    Map.of("problems", problems));
        }
        return new Content(d.formCode(), d.templateVersion().strip(), d.ownerModule(), d.titleVi(), d.titleEn(),
                d.outputFormat(), d.validFrom(), d.validTo(), fields,
                d.xsd() == null || d.xsd().isBlank() ? null : d.xsd(),
                d.legalReferences() == null ? List.of() : d.legalReferences());
    }

    private TemplateRow require(UUID id, boolean lock) {
        return store.find(id, lock).orElseThrow(() -> ApiException.notFound("statutory template", id));
    }

    private static void requireStatus(TemplateRow t, String status) {
        if (!status.equals(t.status())) {
            throw ApiException.conflict("invalid-status-transition", "The template is " + t.status()
                    + ", expected " + status);
        }
    }

    /** Hash of what the portal sees: form, version, format, mapping and XSD. */
    static String sha256(TemplateRow t) {
        String canonical = String.join("\n", t.formCode(), t.templateVersion(), t.outputFormat(),
                TemplateRows.write(t.fields()), t.xsd() == null ? "" : t.xsd());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
