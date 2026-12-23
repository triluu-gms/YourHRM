package vn.yourhrm.core.internal.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.application.CustomFieldService.Definition;
import vn.yourhrm.core.internal.application.CustomFieldService.DefinitionCommand;
import vn.yourhrm.core.internal.application.NotificationTemplateOverrideService.OverrideCommand;
import vn.yourhrm.core.internal.application.RoleService.Grant;
import vn.yourhrm.core.internal.application.SequenceService.SequenceCommand;
import vn.yourhrm.core.internal.application.SequenceService.SequenceView;
import vn.yourhrm.core.internal.application.SodService.RuleCommand;
import vn.yourhrm.core.internal.application.SodService.RuleView;
import vn.yourhrm.core.internal.application.TenantCodeListService.ListCommand;
import vn.yourhrm.core.internal.application.TenantCodeListService.ValueCommand;
import vn.yourhrm.core.internal.application.TenantCodeListService.ValueView;
import vn.yourhrm.core.internal.domain.FieldMaskLevel;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Export / import of the tenant's Core configuration between environments of the same tenant (NFR-CORE-013, e.g. UAT
 * → PROD). Everything is matched by business key (role code, rule code, event × channel × locale, setting key,
 * series code, list / value code, target × field code), never by id, so the bundle is portable. Organisation-bound
 * data (legal-entity / location level settings, role assignments, users) is never in the bundle.
 *
 * <p>Import is a dry run by default: a plan per item (CREATE / UPDATE / UNCHANGED / SKIPPED / ERROR). Applying it is
 * all-or-nothing: a plan with errors is refused, and a failure while applying rolls everything back. Both directions
 * are recorded in {@code core.config_transfer}; every change is row-audited by the target tables.
 */
@Service
public class ConfigTransferService {

    public static final String FORMAT = "yourhrm.core.config";
    public static final int FORMAT_VERSION = 1;
    public static final List<String> SECTIONS = List.of("ROLES", "SOD_RULES", "NOTIFICATION_TEMPLATES", "SETTINGS",
            "SEQUENCES", "CODE_LISTS", "CUSTOM_FIELDS", "WORKFLOW_DEFINITIONS");

    private final JdbcClient jdbc;
    private final CoreJson json;
    private final BusinessClock clock;
    private final RoleService roles;
    private final SodService sod;
    private final NotificationTemplateOverrideService templates;
    private final SettingsService settings;
    private final SequenceService sequences;
    private final TenantCodeListService codeLists;
    private final CustomFieldService customFields;
    private final WorkflowDefinitionService workflowDefinitions;

    public ConfigTransferService(JdbcClient jdbc, CoreJson json, BusinessClock clock, RoleService roles,
            SodService sod, NotificationTemplateOverrideService templates, SettingsService settings,
            SequenceService sequences, TenantCodeListService codeLists, CustomFieldService customFields,
            WorkflowDefinitionService workflowDefinitions) {
        this.workflowDefinitions = workflowDefinitions;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.roles = roles;
        this.sod = sod;
        this.templates = templates;
        this.settings = settings;
        this.sequences = sequences;
        this.codeLists = codeLists;
        this.customFields = customFields;
    }

    /** One planned change. */
    public record PlanItem(String section, String key, String action, String message) {
    }

    public record ImportResult(UUID transferId, boolean dryRun, boolean applied, String bundleSha256,
            Map<String, Map<String, Integer>> summary, List<PlanItem> items) {
    }

    // ================================================================================================ export

    @Transactional
    public Map<String, Object> export(List<String> requested, String sourceEnv) {
        List<String> sections = sections(requested);
        Map<String, Object> content = new LinkedHashMap<>();
        for (String s : sections) {
            content.put(s, switch (s) {
                case "ROLES" -> exportRoles();
                case "SOD_RULES" -> sod.list().stream().filter(r -> !r.system()).map(ConfigTransferService::rule).toList();
                case "NOTIFICATION_TEMPLATES" -> templates.list(null).stream().filter(e -> e.override() != null)
                        .map(e -> ordered("eventCode", e.eventCode(), "channel", e.channel(), "locale", e.locale(),
                                "subject", e.override().subject(), "body", e.override().body(), "bodyFormat",
                                e.override().bodyFormat()))
                        .toList();
                case "SETTINGS" -> exportSettings();
                case "SEQUENCES" -> sequences.list().stream().map(q -> ordered("code", q.code(), "name", q.name(),
                        "scopeLevel", q.scopeLevel(), "pattern", q.pattern(), "resetRule", q.resetRule(), "gapFree",
                        q.gapFree(), "startValue", q.startValue(), "incrementBy", q.incrementBy(), "status",
                        q.status())).toList();
                case "CODE_LISTS" -> exportCodeLists();
                case "CUSTOM_FIELDS" -> customFields.list(null, null, true).stream().map(ConfigTransferService::field)
                        .toList();
                case "WORKFLOW_DEFINITIONS" -> exportWorkflowDefinitions();
                default -> throw new IllegalStateException(s);
            });
        }
        String sha = sha256(json.write(content));
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("format", FORMAT);
        bundle.put("formatVersion", FORMAT_VERSION);
        bundle.put("exportedAt", Instant.now().toString());
        bundle.put("sourceEnv", sourceEnv);
        bundle.put("sha256", sha);
        bundle.put("sections", content);
        record(sections, "EXPORT", sourceEnv, sha, false, Map.of());
        return bundle;
    }

    private List<Map<String, Object>> exportRoles() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RoleService.RoleSummary r : roles.list(null)) {
            if (r.system()) {
                continue; // system roles are seeded per tenant from the vendor template
            }
            RoleService.RoleDetail d = roles.get(r.id());
            out.add(ordered("code", d.code(), "nameVi", d.nameVi(), "nameEn", d.nameEn(), "permissions",
                    d.permissions().stream().sorted((a, b) -> a.code().compareTo(b.code()))
                            .map(g -> ordered("code", g.code(), "fieldMaskLevel", g.fieldMaskLevel().name())).toList()));
        }
        return out;
    }

    private List<Map<String, Object>> exportSettings() {
        LocalDate today = clock.today();
        return jdbc.sql("""
                        select setting_key, value::text from core.setting_value
                         where tenant_id = :t and scope_level = 'TENANT' and valid_from <= :d
                           and (valid_to is null or valid_to > :d)
                         order by setting_key""")
                .param("t", tenant()).param("d", today)
                .query((rs, n) -> ordered("key", rs.getString(1), "value", json.value(rs.getString(2)))).list();
    }

    private List<Map<String, Object>> exportCodeLists() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TenantCodeListService.ListView l : codeLists.lists()) {
            boolean tenantList = "TENANT".equals(l.origin());
            List<Map<String, Object>> values = codeLists.values(l.listCode()).stream()
                    .filter(v -> !"VENDOR".equals(v.origin()))
                    .map(v -> ordered("valueCode", v.valueCode(), "origin", v.origin(), "labelVi", v.labelVi(),
                            "labelEn", v.labelEn(), "sortOrder", v.sortOrder(), "attributes", v.attributes(),
                            "active", v.active(), "validFrom", str(v.validFrom()), "validTo", str(v.validTo())))
                    .toList();
            if (!tenantList && values.isEmpty()) {
                continue;
            }
            out.add(ordered("listCode", l.listCode(), "tenantList", tenantList, "nameVi", l.nameVi(), "nameEn",
                    l.nameEn(), "description", l.description(), "active", l.active(), "values", values));
        }
        return out;
    }

    private List<Map<String, Object>> exportWorkflowDefinitions() {
        // The published versions in force today; imported back as designer drafts (planWorkflowDefinitions).
        return jdbc.sql("""
                        select d.process_type_code, d.code, d.name_vi, d.name_en, d.match_priority, d.status,
                               v.conditions::text, v.steps::text, v.on_resolver_failure, v.valid_from,
                               v.reresolve_on_org_change
                          from core.workflow_definition d
                          join core.workflow_definition_version v on v.tenant_id = d.tenant_id
                                                                  and v.workflow_definition_id = d.id
                         where d.tenant_id = :t and v.status = 'PUBLISHED' and v.valid_from <= :d
                           and (v.valid_to is null or v.valid_to > :d)
                         order by d.code""")
                .param("t", tenant()).param("d", clock.today())
                .query((rs, n) -> ordered("processTypeCode", rs.getString(1), "code", rs.getString(2), "nameVi",
                        rs.getString(3), "nameEn", rs.getString(4), "matchPriority", rs.getInt(5), "status",
                        rs.getString(6), "conditions", json.value(rs.getString(7)), "steps",
                        json.value(rs.getString(8)), "onResolverFailure", rs.getString(9), "validFrom",
                        rs.getDate(10).toLocalDate().toString(), "reresolveOnOrgChange", rs.getBoolean(11)))
                .list();
    }

    // ================================================================================================ import

    @Transactional
    @SuppressWarnings("unchecked")
    public ImportResult importBundle(Map<String, Object> bundle, boolean dryRun, List<String> requested) {
        if (!FORMAT.equals(bundle.get("format"))) {
            throw ApiException.unprocessable("invalid-bundle", "Not a YourHRM Core configuration bundle");
        }
        if (!(bundle.get("formatVersion") instanceof Number v) || v.intValue() != FORMAT_VERSION) {
            throw ApiException.unprocessable("unsupported-format-version",
                    "Bundle format version " + bundle.get("formatVersion") + " is not supported");
        }
        if (!(bundle.get("sections") instanceof Map<?, ?> raw)) {
            throw ApiException.unprocessable("invalid-bundle", "The bundle has no sections");
        }
        Map<String, Object> content = (Map<String, Object>) raw;
        String sha = sha256(json.write(content));
        if (bundle.get("sha256") != null && !sha.equals(bundle.get("sha256"))) {
            throw ApiException.unprocessable("checksum-mismatch", "The bundle was changed after export");
        }
        List<String> sections = sections(requested).stream().filter(content::containsKey).toList();
        List<PlanItem> plan = new ArrayList<>();
        for (String s : sections) {
            List<Map<String, Object>> items = (List<Map<String, Object>>) content.get(s);
            plan.addAll(switch (s) {
                case "ROLES" -> planRoles(items);
                case "SOD_RULES" -> planSod(items);
                case "NOTIFICATION_TEMPLATES" -> planTemplates(items);
                case "SETTINGS" -> planSettings(items);
                case "SEQUENCES" -> planSequences(items);
                case "CODE_LISTS" -> planCodeLists(items);
                case "CUSTOM_FIELDS" -> planCustomFields(items);
                case "WORKFLOW_DEFINITIONS" -> planWorkflowDefinitions(items);
                default -> List.of();
            });
        }
        boolean hasErrors = plan.stream().anyMatch(p -> "ERROR".equals(p.action()));
        boolean apply = !dryRun && !hasErrors;
        if (!dryRun && hasErrors) {
            throw ApiException.unprocessable("import-plan-has-errors", "Fix the errors before importing",
                    Map.of("items", plan.stream().filter(p -> "ERROR".equals(p.action())).toList()));
        }
        if (apply) {
            for (String s : sections) {
                List<Map<String, Object>> items = (List<Map<String, Object>>) content.get(s);
                Set<String> todo = new LinkedHashSet<>();
                plan.stream().filter(p -> p.section().equals(s) && Set.of("CREATE", "UPDATE").contains(p.action()))
                        .forEach(p -> todo.add(p.key()));
                applySection(s, items, todo);
            }
        }
        Map<String, Map<String, Integer>> summary = new LinkedHashMap<>();
        for (PlanItem p : plan) {
            summary.computeIfAbsent(p.section(), k -> new LinkedHashMap<>()).merge(p.action(), 1, Integer::sum);
        }
        UUID id = record(sections, "IMPORT", (String) bundle.get("sourceEnv"), sha, dryRun, summary);
        return new ImportResult(id, dryRun, apply, sha, summary, plan);
    }

    // ------------------------------------------------------------------------------------ plans

    /**
     * Workflow definitions are imported as drafts of the designer (BR-CORE-051), never published by the import: the
     * admin reviews and publishes them with an activation date. Ids in conditions or resolver parameters (legal
     * entities, units, users, positions) come from the source environment and are flagged for review.
     */
    private List<PlanItem> planWorkflowDefinitions(List<Map<String, Object>> items) {
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String key = String.valueOf(i.get("code"));
            try {
                WorkflowDefinitionService.DefinitionContent c = workflowDefinitions.bundleContent(i);
                boolean exists = workflowDefinitions.checkDraft(c);
                if (exists && workflowDefinitions.matchesPublished(c)) {
                    out.add(new PlanItem("WORKFLOW_DEFINITIONS", key, "UNCHANGED", null));
                    continue;
                }
                String note = exists ? "Saved as the definition's draft; publish it in the designer"
                        : "Created as a draft; publish it in the designer";
                if (mentionsIds(i.get("conditions")) || mentionsIds(i.get("steps"))) {
                    note += "; it refers to ids of the source environment (conditions or approvers), review them";
                }
                out.add(new PlanItem("WORKFLOW_DEFINITIONS", key, exists ? "UPDATE" : "CREATE", note));
            } catch (ApiException e) {
                out.add(new PlanItem("WORKFLOW_DEFINITIONS", key, "ERROR", e.getMessage()));
            }
        }
        return out;
    }

    private static final java.util.regex.Pattern UUID_TEXT = java.util.regex.Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private boolean mentionsIds(Object value) {
        return value != null && UUID_TEXT.matcher(json.write(value)).find();
    }

    private List<PlanItem> planRoles(List<Map<String, Object>> items) {
        List<PlanItem> out = new ArrayList<>();
        Map<String, RoleService.RoleSummary> existing = new LinkedHashMap<>();
        roles.list(null).forEach(r -> existing.put(r.code(), r));
        for (Map<String, Object> i : items) {
            String code = s(i, "code");
            RoleService.RoleSummary current = existing.get(code);
            if (current != null && current.system()) {
                out.add(new PlanItem("ROLES", code, "SKIPPED", "System role"));
                continue;
            }
            List<String> unknown = grants(i).stream().map(Grant::code).filter(p -> !permissionExists(p)).toList();
            if (!unknown.isEmpty()) {
                out.add(new PlanItem("ROLES", code, "ERROR", "Unknown permissions " + unknown));
                continue;
            }
            if (current == null) {
                out.add(new PlanItem("ROLES", code, "CREATE", null));
                continue;
            }
            RoleService.RoleDetail d = roles.get(current.id());
            boolean same = Objects.equals(d.nameVi(), s(i, "nameVi")) && Objects.equals(d.nameEn(), s(i, "nameEn"))
                    && Set.copyOf(d.permissions()).equals(Set.copyOf(grants(i)));
            out.add(new PlanItem("ROLES", code, same ? "UNCHANGED" : "UPDATE", null));
        }
        return out;
    }

    private List<PlanItem> planSod(List<Map<String, Object>> items) {
        Map<String, RuleView> existing = new LinkedHashMap<>();
        sod.list().forEach(r -> existing.put(r.code(), r));
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String code = s(i, "code");
            if (!permissionExists(s(i, "permissionA")) || !permissionExists(s(i, "permissionB"))) {
                out.add(new PlanItem("SOD_RULES", code, "ERROR", "Unknown permission"));
                continue;
            }
            RuleView r = existing.get(code);
            if (r == null) {
                out.add(new PlanItem("SOD_RULES", code, "CREATE", null));
            } else if (r.system()) {
                out.add(new PlanItem("SOD_RULES", code, "SKIPPED", "System rule"));
            } else {
                out.add(new PlanItem("SOD_RULES", code, rule(r).equals(new LinkedHashMap<>(i)) ? "UNCHANGED" : "UPDATE",
                        null));
            }
        }
        return out;
    }

    private List<PlanItem> planTemplates(List<Map<String, Object>> items) {
        Map<String, NotificationTemplateOverrideService.Entry> existing = new LinkedHashMap<>();
        templates.list(null).forEach(e -> existing.put(e.eventCode() + "/" + e.channel() + "/" + e.locale(), e));
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String key = s(i, "eventCode") + "/" + s(i, "channel") + "/" + s(i, "locale");
            var e = existing.get(key);
            if (e == null) {
                out.add(new PlanItem("NOTIFICATION_TEMPLATES", key, "ERROR", "No such event / channel / locale here"));
            } else if (e.override() != null && Objects.equals(e.override().subject(), s(i, "subject"))
                    && Objects.equals(e.override().body(), s(i, "body"))
                    && Objects.equals(e.override().bodyFormat(), s(i, "bodyFormat"))) {
                out.add(new PlanItem("NOTIFICATION_TEMPLATES", key, "UNCHANGED", null));
            } else {
                out.add(new PlanItem("NOTIFICATION_TEMPLATES", key, e.override() == null ? "CREATE" : "UPDATE", null));
            }
        }
        return out;
    }

    private List<PlanItem> planSettings(List<Map<String, Object>> items) {
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String key = s(i, "key");
            Optional<String> current = jdbc.sql("""
                            select value::text from core.setting_value
                             where tenant_id = :t and setting_key = :k and scope_level = 'TENANT' and valid_from <= :d
                               and (valid_to is null or valid_to > :d)""")
                    .param("t", tenant()).param("k", key).param("d", clock.today()).query(String.class).optional();
            boolean known = jdbc.sql("select exists (select 1 from core.setting_definition where setting_key = :k and is_active)")
                    .param("k", key).query(Boolean.class).single();
            if (!known) {
                out.add(new PlanItem("SETTINGS", key, "ERROR", "Unknown setting"));
            } else if (current.isPresent() && Objects.equals(json.value(current.get()), i.get("value"))) {
                out.add(new PlanItem("SETTINGS", key, "UNCHANGED", null));
            } else {
                out.add(new PlanItem("SETTINGS", key, current.isPresent() ? "UPDATE" : "CREATE", null));
            }
        }
        return out;
    }

    private List<PlanItem> planSequences(List<Map<String, Object>> items) {
        Map<String, SequenceView> existing = new LinkedHashMap<>();
        sequences.list().forEach(q -> existing.put(q.code(), q));
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String code = s(i, "code");
            SequenceView q = existing.get(code);
            if (q == null) {
                out.add(new PlanItem("SEQUENCES", code, "CREATE", null));
            } else if (!Objects.equals(q.scopeLevel(), s(i, "scopeLevel"))) {
                out.add(new PlanItem("SEQUENCES", code, "ERROR", "The scope of an existing series cannot change"));
            } else {
                boolean same = Objects.equals(q.name(), s(i, "name")) && Objects.equals(q.pattern(), s(i, "pattern"))
                        && Objects.equals(q.resetRule(), s(i, "resetRule")) && q.gapFree() == b(i, "gapFree")
                        && q.incrementBy() == n(i, "incrementBy") && Objects.equals(q.status(), s(i, "status"));
                out.add(new PlanItem("SEQUENCES", code, same ? "UNCHANGED" : "UPDATE", null));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<PlanItem> planCodeLists(List<Map<String, Object>> items) {
        Map<String, TenantCodeListService.ListView> existing = new LinkedHashMap<>();
        codeLists.lists().forEach(l -> existing.put(l.listCode(), l));
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String list = s(i, "listCode");
            var l = existing.get(list);
            boolean tenantList = b(i, "tenantList");
            if (l == null && !tenantList) {
                out.add(new PlanItem("CODE_LISTS", list, "ERROR", "Vendor list missing in this environment"));
                continue;
            }
            if (tenantList) {
                boolean same = l != null && Objects.equals(l.nameVi(), s(i, "nameVi"))
                        && Objects.equals(l.nameEn(), s(i, "nameEn")) && l.active() == b(i, "active");
                out.add(new PlanItem("CODE_LISTS", list, l == null ? "CREATE" : same ? "UNCHANGED" : "UPDATE", null));
            }
            Map<String, ValueView> values = new LinkedHashMap<>();
            if (l != null) {
                codeLists.values(list).forEach(v -> values.put(v.valueCode(), v));
            }
            for (Map<String, Object> v : (List<Map<String, Object>>) i.get("values")) {
                String key = list + "/" + s(v, "valueCode");
                ValueView cur = values.get(s(v, "valueCode"));
                if ("OVERRIDE".equals(s(v, "origin"))) {
                    if (cur == null) {
                        out.add(new PlanItem("CODE_LISTS", key, "ERROR", "Vendor value missing in this environment"));
                    } else {
                        out.add(new PlanItem("CODE_LISTS", key,
                                "OVERRIDE".equals(cur.origin()) && cur.active() == b(v, "active") ? "UNCHANGED"
                                        : "UPDATE", null));
                    }
                } else if (cur == null) {
                    out.add(new PlanItem("CODE_LISTS", key, "CREATE", null));
                } else if ("VENDOR".equals(cur.origin())) {
                    out.add(new PlanItem("CODE_LISTS", key, "ERROR", "The code is a vendor value here"));
                } else {
                    boolean same = Objects.equals(cur.labelVi(), s(v, "labelVi"))
                            && Objects.equals(cur.labelEn(), s(v, "labelEn")) && cur.sortOrder() == n(v, "sortOrder")
                            && cur.active() == b(v, "active") && Objects.equals(str(cur.validFrom()), s(v, "validFrom"))
                            && Objects.equals(str(cur.validTo()), s(v, "validTo"));
                    out.add(new PlanItem("CODE_LISTS", key, same ? "UNCHANGED" : "UPDATE", null));
                }
            }
        }
        return out;
    }

    private List<PlanItem> planCustomFields(List<Map<String, Object>> items) {
        Map<String, Definition> existing = new LinkedHashMap<>();
        customFields.list(null, null, true).forEach(d -> existing.put(fieldKey(d.targetSchema(), d.targetTable(),
                d.code()), d));
        Set<String> targets = new LinkedHashSet<>();
        customFields.targets().forEach(t -> targets.add(t.schema() + "." + t.table()));
        List<PlanItem> out = new ArrayList<>();
        for (Map<String, Object> i : items) {
            String key = fieldKey(s(i, "targetSchema"), s(i, "targetTable"), s(i, "code"));
            Definition d = existing.get(key);
            if (!targets.contains(s(i, "targetSchema") + "." + s(i, "targetTable"))) {
                out.add(new PlanItem("CUSTOM_FIELDS", key, "ERROR", "Unknown target entity"));
            } else if (d == null) {
                out.add(new PlanItem("CUSTOM_FIELDS", key, "CREATE", null));
            } else if (!Objects.equals(d.dataType(), s(i, "dataType"))) {
                out.add(new PlanItem("CUSTOM_FIELDS", key, "ERROR", "Type differs from the existing field"));
            } else {
                out.add(new PlanItem("CUSTOM_FIELDS", key, field(d).equals(new LinkedHashMap<>(i)) ? "UNCHANGED"
                        : "UPDATE", null));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------ apply

    @SuppressWarnings("unchecked")
    private void applySection(String section, List<Map<String, Object>> items, Set<String> todo) {
        switch (section) {
            case "ROLES" -> {
                Map<String, RoleService.RoleSummary> existing = new LinkedHashMap<>();
                roles.list(null).forEach(r -> existing.put(r.code(), r));
                for (Map<String, Object> i : items) {
                    if (!todo.contains(s(i, "code"))) {
                        continue;
                    }
                    RoleService.RoleSummary cur = existing.get(s(i, "code"));
                    if (cur == null) {
                        roles.create(s(i, "code"), s(i, "nameVi"), s(i, "nameEn"), grants(i));
                    } else {
                        RoleService.RoleDetail d = roles.update(cur.id(), s(i, "nameVi"), s(i, "nameEn"), cur.version());
                        roles.replacePermissions(cur.id(), grants(i), d.version());
                    }
                }
            }
            case "SOD_RULES" -> {
                Map<String, RuleView> existing = new LinkedHashMap<>();
                sod.list().forEach(r -> existing.put(r.code(), r));
                for (Map<String, Object> i : items) {
                    if (!todo.contains(s(i, "code"))) {
                        continue;
                    }
                    RuleCommand c = new RuleCommand(s(i, "code"), s(i, "name"), s(i, "ruleType"), s(i, "permissionA"),
                            s(i, "permissionB"), s(i, "processTypeCode"), s(i, "enforcement"), s(i, "status"));
                    RuleView cur = existing.get(s(i, "code"));
                    if (cur == null) {
                        sod.create(c);
                    } else {
                        sod.update(cur.id(), c, cur.version());
                    }
                }
            }
            case "NOTIFICATION_TEMPLATES" -> {
                for (Map<String, Object> i : items) {
                    if (todo.contains(s(i, "eventCode") + "/" + s(i, "channel") + "/" + s(i, "locale"))) {
                        templates.save(s(i, "eventCode"), s(i, "channel"), s(i, "locale"),
                                new OverrideCommand(s(i, "subject"), s(i, "body"), s(i, "bodyFormat")));
                    }
                }
            }
            case "SETTINGS" -> {
                for (Map<String, Object> i : items) {
                    if (todo.contains(s(i, "key"))) {
                        settings.set(s(i, "key"), "TENANT", null, null, i.get("value"), clock.today());
                    }
                }
            }
            case "SEQUENCES" -> {
                Map<String, SequenceView> existing = new LinkedHashMap<>();
                sequences.list().forEach(q -> existing.put(q.code(), q));
                for (Map<String, Object> i : items) {
                    if (!todo.contains(s(i, "code"))) {
                        continue;
                    }
                    SequenceCommand c = new SequenceCommand(s(i, "name"), s(i, "scopeLevel"), s(i, "pattern"),
                            s(i, "resetRule"), b(i, "gapFree"), ((Number) i.get("startValue")).longValue(),
                            n(i, "incrementBy"), s(i, "status"));
                    SequenceView cur = existing.get(s(i, "code"));
                    if (cur == null) {
                        sequences.create(s(i, "code"), c);
                    } else {
                        sequences.update(s(i, "code"), c, cur.version());
                    }
                }
            }
            case "CODE_LISTS" -> {
                for (Map<String, Object> i : items) {
                    String list = s(i, "listCode");
                    if (todo.contains(list)) {
                        ListCommand c = new ListCommand(list, s(i, "nameVi"), s(i, "nameEn"), s(i, "description"),
                                b(i, "active"));
                        boolean exists = codeLists.lists().stream().anyMatch(l -> l.listCode().equals(list));
                        if (exists) {
                            codeLists.updateList(list, c);
                        } else {
                            codeLists.createList(c);
                        }
                    }
                    for (Map<String, Object> v : (List<Map<String, Object>>) i.get("values")) {
                        String code = s(v, "valueCode");
                        if (!todo.contains(list + "/" + code)) {
                            continue;
                        }
                        if ("OVERRIDE".equals(s(v, "origin"))) {
                            if (b(v, "active")) {
                                codeLists.restoreVendorValue(list, code);
                            } else {
                                codeLists.deactivateVendorValue(list, code);
                            }
                            continue;
                        }
                        ValueCommand c = new ValueCommand(code, s(v, "labelVi"), s(v, "labelEn"), n(v, "sortOrder"),
                                (Map<String, Object>) v.get("attributes"), b(v, "active"), date(s(v, "validFrom")),
                                date(s(v, "validTo")));
                        boolean exists = codeLists.values(list).stream().anyMatch(x -> x.valueCode().equals(code));
                        if (exists) {
                            codeLists.updateValue(list, code, c, null);
                        } else {
                            codeLists.addValue(list, c);
                        }
                    }
                }
            }
            case "CUSTOM_FIELDS" -> {
                Map<String, Definition> existing = new LinkedHashMap<>();
                customFields.list(null, null, true).forEach(d -> existing.put(fieldKey(d.targetSchema(),
                        d.targetTable(), d.code()), d));
                for (Map<String, Object> i : items) {
                    String key = fieldKey(s(i, "targetSchema"), s(i, "targetTable"), s(i, "code"));
                    if (!todo.contains(key)) {
                        continue;
                    }
                    DefinitionCommand c = new DefinitionCommand(s(i, "targetSchema"), s(i, "targetTable"),
                            s(i, "code"), s(i, "labelVi"), s(i, "labelEn"), s(i, "helpVi"), s(i, "helpEn"),
                            s(i, "dataType"), s(i, "codeListCode"), (Map<String, Object>) i.get("validation"),
                            b(i, "required"), s(i, "piiClass"), s(i, "viewPermission"), s(i, "editPermission"),
                            s(i, "maskStyle"), b(i, "exportable"), b(i, "reportable"), n(i, "sortOrder"),
                            s(i, "status"));
                    Definition cur = existing.get(key);
                    if (cur == null) {
                        customFields.create(c);
                    } else {
                        customFields.update(cur.id(), c, cur.version());
                    }
                }
            }
            case "WORKFLOW_DEFINITIONS" -> {
                // through the designer (BR-CORE-051): saved as the definition's DRAFT, published there by an admin
                for (Map<String, Object> i : items) {
                    if (todo.contains(String.valueOf(i.get("code")))) {
                        workflowDefinitions.saveDraft(workflowDefinitions.bundleContent(i));
                    }
                }
            }
            default -> {
                // unknown section: nothing to apply
            }
        }
    }

    // ------------------------------------------------------------------------------------ history

    @Transactional(readOnly = true)
    public List<Map<String, Object>> history() {
        return jdbc.sql("""
                        select id, direction, sections, source_env, bundle_sha256, dry_run, summary::text, created_at,
                               created_by
                          from core.config_transfer where tenant_id = :t order by created_at desc limit 200""")
                .param("t", tenant())
                .query((rs, n) -> ordered("id", rs.getObject(1, UUID.class), "direction", rs.getString(2), "sections",
                        List.of((String[]) rs.getArray(3).getArray()), "sourceEnv", rs.getString(4), "bundleSha256",
                        rs.getString(5), "dryRun", rs.getBoolean(6), "summary", json.value(rs.getString(7)),
                        "createdAt", rs.getTimestamp(8).toInstant(), "createdBy", rs.getObject(9, UUID.class)))
                .list();
    }

    private UUID record(List<String> sections, String direction, String sourceEnv, String sha, boolean dryRun,
            Map<String, ?> summary) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into core.config_transfer (tenant_id, id, direction, sections, format_version, source_env,
                               bundle_sha256, dry_run, summary, created_by)
                        values (:t, :id, :dir, cast(:s as text[]), :v, :env, :sha, :dry, cast(:sum as jsonb), :u)""")
                .param("t", tenant()).param("id", id).param("dir", direction)
                .param("s", sections.toArray(String[]::new)).param("v", FORMAT_VERSION).param("env", sourceEnv)
                .param("sha", sha).param("dry", dryRun).param("sum", json.write(summary))
                .param("u", TenantContext.current().userAccountId()).update();
        return id;
    }

    // ------------------------------------------------------------------------------------ helpers

    private static List<String> sections(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return SECTIONS;
        }
        for (String s : requested) {
            if (!SECTIONS.contains(s)) {
                throw ApiException.unprocessable("unknown-section", "Unknown section " + s + "; one of " + SECTIONS);
            }
        }
        return SECTIONS.stream().filter(requested::contains).toList();
    }

    private boolean permissionExists(String code) {
        return code != null && jdbc.sql("select exists (select 1 from core.permission where permission_code = :p and is_active)")
                .param("p", code).query(Boolean.class).single();
    }

    @SuppressWarnings("unchecked")
    private static List<Grant> grants(Map<String, Object> role) {
        List<Grant> out = new ArrayList<>();
        for (Map<String, Object> p : (List<Map<String, Object>>) role.getOrDefault("permissions", List.of())) {
            out.add(new Grant(s(p, "code"), FieldMaskLevel.valueOf(
                    p.get("fieldMaskLevel") == null ? "NONE" : s(p, "fieldMaskLevel"))));
        }
        return out;
    }

    private static Map<String, Object> rule(RuleView r) {
        return ordered("code", r.code(), "name", r.name(), "ruleType", r.ruleType(), "permissionA", r.permissionA(),
                "permissionB", r.permissionB(), "processTypeCode", r.processTypeCode(), "enforcement", r.enforcement(),
                "status", r.status());
    }

    private static Map<String, Object> field(Definition d) {
        return ordered("targetSchema", d.targetSchema(), "targetTable", d.targetTable(), "code", d.code(), "labelVi",
                d.labelVi(), "labelEn", d.labelEn(), "helpVi", d.helpVi(), "helpEn", d.helpEn(), "dataType",
                d.dataType(), "codeListCode", d.codeListCode(), "validation", d.validation(), "required", d.required(),
                "piiClass", d.piiClass(), "viewPermission", d.viewPermission(), "editPermission", d.editPermission(),
                "maskStyle", d.maskStyle(), "exportable", d.exportable(), "reportable", d.reportable(), "sortOrder",
                d.sortOrder(), "status", d.status());
    }

    private static String fieldKey(String schema, String table, String code) {
        return schema + "." + table + "." + code;
    }

    /** A map in the given key order; null values are kept (stable JSON for the checksum and comparisons). */
    static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String s(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? null : v.toString();
    }

    private static boolean b(Map<String, Object> m, String k) {
        return Boolean.TRUE.equals(m.get(k));
    }

    private static int n(Map<String, Object> m, String k) {
        return m.get(k) instanceof Number x ? x.intValue() : 0;
    }

    private static String str(LocalDate d) {
        return d == null ? null : d.toString();
    }

    private static LocalDate date(String s) {
        return s == null ? null : LocalDate.parse(s);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
