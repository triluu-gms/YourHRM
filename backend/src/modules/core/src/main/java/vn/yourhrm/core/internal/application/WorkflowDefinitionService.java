package vn.yourhrm.core.internal.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.StepCondition;
import vn.yourhrm.shared.workflow.api.StepTemplate.BreachAction;
import vn.yourhrm.shared.workflow.api.StepTemplate.StepType;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Workflow definitions (US-CORE-051; the no-code designer of BR-CORE-051 saves drafts and publishes them, P2).
 * Sources:
 * <ul>
 *   <li>the vendor default of each process type, materialised for a tenant on its first submit;</li>
 *   <li>tenant flows loaded by support through the API (no code change).</li>
 * </ul>
 * Publishing creates a new immutable version; the previous published version ends where the new one starts, and
 * running instances keep the version they started with. At submit the most specific matching definition wins:
 * most condition dimensions first, then the lowest {@code match_priority}, then the code.
 */
@Service
public class WorkflowDefinitionService {

    /** Step resolvers that need data not built yet (functional managers, P3); they resolve to nothing. */
    static final Set<ApproverResolver.Type> UNSUPPORTED = Set.of(ApproverResolver.Type.FUNCTIONAL_MANAGER);

    private final JdbcClient jdbc;
    private final CoreJson json;
    private final ProcessTypeRegistrar processTypes;
    private final BusinessClock clock;
    private final ApproverChainResolver resolver;

    public WorkflowDefinitionService(JdbcClient jdbc, CoreJson json, ProcessTypeRegistrar processTypes,
            BusinessClock clock, ApproverChainResolver resolver) {
        this.resolver = resolver;
        this.jdbc = jdbc;
        this.json = json;
        this.processTypes = processTypes;
        this.clock = clock;
    }

    /**
     * Applicability (DDL {@code workflow_definition_version.conditions}); empty sets match anything. Org units match
     * with their subtree; {@code fields} keys must be condition fields of the process type.
     */
    public record Conditions(Set<UUID> legalEntityIds, Set<UUID> orgUnitIds, Set<UUID> locationIds,
            Set<UUID> employeeCategoryIds, Map<String, List<String>> fields, Set<UUID> gradeIds,
            List<StepCondition> rules) {

        public Conditions {
            legalEntityIds = legalEntityIds == null ? Set.of() : Set.copyOf(legalEntityIds);
            orgUnitIds = orgUnitIds == null ? Set.of() : Set.copyOf(orgUnitIds);
            locationIds = locationIds == null ? Set.of() : Set.copyOf(locationIds);
            employeeCategoryIds = employeeCategoryIds == null ? Set.of() : Set.copyOf(employeeCategoryIds);
            fields = fields == null ? Map.of() : Map.copyOf(fields);
            gradeIds = gradeIds == null ? Set.of() : Set.copyOf(gradeIds);
            rules = rules == null ? List.of() : List.copyOf(rules);
        }

        public Conditions(Set<UUID> legalEntityIds, Set<UUID> orgUnitIds, Set<UUID> locationIds,
                Set<UUID> employeeCategoryIds, Map<String, List<String>> fields) {
            this(legalEntityIds, orgUnitIds, locationIds, employeeCategoryIds, fields, null, null);
        }

        public static Conditions none() {
            return new Conditions(null, null, null, null, null, null, null);
        }

        int specificity() {
            return (legalEntityIds.isEmpty() ? 0 : 1) + (orgUnitIds.isEmpty() ? 0 : 1) + (locationIds.isEmpty() ? 0 : 1)
                    + (employeeCategoryIds.isEmpty() ? 0 : 1) + fields.size() + (gradeIds.isEmpty() ? 0 : 1)
                    + rules.size();
        }
    }

    public record DefinitionView(UUID id, String processTypeCode, String code, String nameVi, String nameEn,
            int matchPriority, String status, List<VersionView> versions) {
    }

    public record VersionView(UUID id, int versionNo, String status, LocalDate validFrom, LocalDate validTo,
            Conditions conditions, List<StepTemplate> steps, String onResolverFailure, boolean reresolveOnOrgChange,
            Instant publishedAt) {
    }

    /** The definition version chosen for a request. */
    public record Selected(UUID versionId, String code, List<StepTemplate> steps, String onResolverFailure) {
    }

    // ------------------------------------------------------------------------------------ publishing

    /** What a designer saves: the definition header and the content of a version (BR-CORE-051). */
    public record DefinitionContent(String processTypeCode, String code, String nameVi, String nameEn,
            Integer matchPriority, Conditions conditions, List<StepTemplate> steps, String onResolverFailure,
            boolean reresolveOnOrgChange) {

        public DefinitionContent {
            conditions = conditions == null ? Conditions.none() : conditions;
            onResolverFailure = onResolverFailure == null ? "ESCALATE_UP" : onResolverFailure;
        }
    }

    /** Creates the definition if needed and publishes a new version of it from {@code validFrom}. */
    @Transactional
    public DefinitionView publish(String processTypeCode, String code, String nameVi, String nameEn,
            Integer matchPriority, Conditions conditions, List<StepTemplate> steps, String onResolverFailure,
            LocalDate validFrom) {
        return publish(new DefinitionContent(processTypeCode, code, nameVi, nameEn, matchPriority, conditions, steps,
                onResolverFailure, false), validFrom);
    }

    /** Creates the definition if needed and publishes a new version of it from {@code validFrom}. */
    @Transactional
    public DefinitionView publish(DefinitionContent c, LocalDate validFrom) {
        UUID tenant = TenantContext.current().tenantId();
        validate(c.conditions(), c.steps(), c.onResolverFailure(), processType(c.processTypeCode()));
        lockDefinitions(tenant);
        UUID defId = upsertHeader(tenant, c);
        closeRunningVersion(tenant, defId, c.code(), validFrom);
        UUID versionId = Ids.newId();
        insertVersion(tenant, defId, versionId, c, "DRAFT", clock.today());
        markPublished(tenant, versionId, c, validFrom);
        return get(defId);
    }

    /**
     * Saves the draft of a definition (the no-code designer, BR-CORE-051): creates the definition by code if needed,
     * then updates its open DRAFT version or creates one. A draft is validated like a published version but never
     * matched; publishing it gives it its activation date.
     */
    @Transactional
    public DefinitionView saveDraft(DefinitionContent c) {
        UUID tenant = TenantContext.current().tenantId();
        validate(c.conditions(), c.steps(), c.onResolverFailure(), processType(c.processTypeCode()));
        lockDefinitions(tenant);
        UUID defId = upsertHeader(tenant, c);
        Optional<UUID> draft = jdbc.sql("""
                        select id from core.workflow_definition_version
                         where tenant_id = :t and workflow_definition_id = :d and status = 'DRAFT'""")
                .param("t", tenant).param("d", defId).query(UUID.class).optional();
        if (draft.isPresent()) {
            jdbc.sql("""
                            update core.workflow_definition_version
                               set conditions = cast(:cond as jsonb), steps = cast(:steps as jsonb),
                                   on_resolver_failure = :fallback, reresolve_on_org_change = :rr,
                                   updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("cond", json.write(c.conditions())).param("steps", json.write(c.steps()))
                    .param("fallback", c.onResolverFailure()).param("rr", c.reresolveOnOrgChange())
                    .param("actor", TenantContext.current().userAccountId()).param("t", tenant)
                    .param("id", draft.get()).update();
        } else {
            insertVersion(tenant, defId, Ids.newId(), c, "DRAFT", clock.today());
        }
        return get(defId);
    }

    /**
     * A definition of a configuration bundle (NFR-CORE-013 config transfer, as exported by
     * {@code ConfigTransferService}) as draft content. Throws 422 when the item is malformed.
     */
    public DefinitionContent bundleContent(Map<String, Object> item) {
        try {
            Object steps = item.get("steps");
            if (!(steps instanceof List<?> list) || list.isEmpty()) {
                throw ApiException.unprocessable("invalid-steps", "The definition has no steps");
            }
            Object priority = item.get("matchPriority");
            return new DefinitionContent(String.valueOf(item.get("processTypeCode")), String.valueOf(item.get("code")),
                    String.valueOf(item.get("nameVi")), item.get("nameEn") == null ? null : String.valueOf(item.get("nameEn")),
                    priority instanceof Number n ? n.intValue() : null,
                    conditions(item.get("conditions") == null ? null : json.write(item.get("conditions"))),
                    json.steps(json.write(steps)),
                    item.get("onResolverFailure") == null ? null : String.valueOf(item.get("onResolverFailure")),
                    Boolean.TRUE.equals(item.get("reresolveOnOrgChange")));
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("invalid-steps", "Malformed workflow definition: " + e.getMessage());
        }
    }

    /**
     * Checks draft content as {@link #saveDraft} would, without saving; returns whether a definition with the code
     * exists already (its draft would be updated).
     */
    @Transactional(readOnly = true)
    public boolean checkDraft(DefinitionContent c) {
        validate(c.conditions(), c.steps(), c.onResolverFailure(), processType(c.processTypeCode()));
        Optional<String> existing = jdbc.sql("""
                        select process_type_code from core.workflow_definition where tenant_id = :t and code = :c""")
                .param("t", TenantContext.current().tenantId()).param("c", c.code()).query(String.class).optional();
        if (existing.isPresent() && !existing.get().equals(c.processTypeCode())) {
            throw ApiException.conflict("workflow-definition-code-taken",
                    "Definition " + c.code() + " belongs to process type " + existing.get());
        }
        return existing.isPresent();
    }

    /** Whether the version of definition {@code c.code()} in force today already has exactly this content. */
    @Transactional(readOnly = true)
    public boolean matchesPublished(DefinitionContent c) {
        return jdbc.sql("""
                        select exists (select 1 from core.workflow_definition d
                                         join core.workflow_definition_version v
                                           on v.tenant_id = d.tenant_id and v.workflow_definition_id = d.id
                                        where d.tenant_id = :t and d.code = :c and d.process_type_code = :pt
                                          and d.name_vi = :vi and d.name_en is not distinct from :en
                                          and d.match_priority = :p and v.status = 'PUBLISHED'
                                          and v.valid_from <= :d and (v.valid_to is null or v.valid_to > :d)
                                          and v.steps = cast(:steps as jsonb) and v.conditions = cast(:cond as jsonb)
                                          and v.on_resolver_failure = :fallback
                                          and v.reresolve_on_org_change = :rr)""")
                .param("t", TenantContext.current().tenantId()).param("c", c.code()).param("pt", c.processTypeCode())
                .param("vi", c.nameVi()).param("en", c.nameEn())
                .param("p", c.matchPriority() == null ? 100 : c.matchPriority()).param("d", clock.today())
                .param("steps", json.write(c.steps())).param("cond", json.write(c.conditions()))
                .param("fallback", c.onResolverFailure()).param("rr", c.reresolveOnOrgChange())
                .query(Boolean.class).single();
    }

    /** Publishes the draft {@code versionId} of a definition from {@code validFrom} (its activation date). */
    @Transactional
    public DefinitionView publishDraft(UUID definitionId, UUID versionId, LocalDate validFrom) {
        UUID tenant = TenantContext.current().tenantId();
        lockDefinitions(tenant);
        DefinitionView def = get(definitionId);
        VersionView v = def.versions().stream().filter(x -> x.id().equals(versionId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Workflow definition version", versionId));
        if (!"DRAFT".equals(v.status())) {
            throw ApiException.conflict("version-not-draft", "Version " + v.versionNo() + " is " + v.status());
        }
        DefinitionContent c = new DefinitionContent(def.processTypeCode(), def.code(), def.nameVi(), def.nameEn(),
                def.matchPriority(), v.conditions(), v.steps(), v.onResolverFailure(), v.reresolveOnOrgChange());
        validate(c.conditions(), c.steps(), c.onResolverFailure(), processType(c.processTypeCode()));
        closeRunningVersion(tenant, definitionId, def.code(), validFrom);
        markPublished(tenant, versionId, c, validFrom);
        jdbc.sql("update core.workflow_definition set status = 'ACTIVE', updated_by = :a, version = version + 1 "
                        + "where tenant_id = :t and id = :id")
                .param("a", TenantContext.current().userAccountId()).param("t", tenant).param("id", definitionId)
                .update();
        return get(definitionId);
    }

    /** Discards a draft version. */
    @Transactional
    public DefinitionView deleteDraft(UUID definitionId, UUID versionId) {
        UUID tenant = TenantContext.current().tenantId();
        int deleted = jdbc.sql("""
                        delete from core.workflow_definition_version
                         where tenant_id = :t and workflow_definition_id = :d and id = :id and status = 'DRAFT'""")
                .param("t", tenant).param("d", definitionId).param("id", versionId).update();
        if (deleted == 0) {
            throw ApiException.conflict("version-not-draft", "Only a draft version can be discarded");
        }
        return get(definitionId);
    }

    /**
     * Switches a definition on or off (INACTIVE definitions are not matched; running instances keep their version).
     * The vendor default cannot be switched off while it is the only definition of its process type.
     */
    @Transactional
    public DefinitionView setStatus(UUID definitionId, String status) {
        if (!List.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status must be ACTIVE or INACTIVE");
        }
        UUID tenant = TenantContext.current().tenantId();
        DefinitionView def = get(definitionId);
        jdbc.sql("""
                        update core.workflow_definition set status = :s, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("a", TenantContext.current().userAccountId()).param("t", tenant)
                .param("id", def.id()).update();
        return get(definitionId);
    }

    private void lockDefinitions(UUID tenant) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('core.workflow_definition:' || cast(:t as text), 0))")
                .param("t", tenant).query((rs, n) -> 1).single();
    }

    private UUID upsertHeader(UUID tenant, DefinitionContent c) {
        record Def(UUID id, String processType) {
        }
        Optional<Def> existing = jdbc.sql("""
                        select id, process_type_code from core.workflow_definition where tenant_id = :t and code = :c""")
                .param("t", tenant).param("c", c.code())
                .query((rs, n) -> new Def(rs.getObject(1, UUID.class), rs.getString(2))).optional();
        UUID actor = TenantContext.current().userAccountId();
        int priority = c.matchPriority() == null ? 100 : c.matchPriority();
        if (existing.isPresent()) {
            if (!existing.get().processType().equals(c.processTypeCode())) {
                throw ApiException.conflict("workflow-definition-code-taken",
                        "Definition " + c.code() + " belongs to process type " + existing.get().processType());
            }
            jdbc.sql("""
                            update core.workflow_definition set name_vi = :vi, name_en = :en, match_priority = :p,
                                   status = 'ACTIVE', updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("vi", c.nameVi()).param("en", c.nameEn()).param("p", priority).param("actor", actor)
                    .param("t", tenant).param("id", existing.get().id()).update();
            return existing.get().id();
        }
        UUID defId = Ids.newId();
        jdbc.sql("""
                        insert into core.workflow_definition (tenant_id, id, process_type_code, code, name_vi, name_en,
                               match_priority, created_by, updated_by)
                        values (:t, :id, :pt, :c, :vi, :en, :p, :actor, :actor)""")
                .param("t", tenant).param("id", defId).param("pt", c.processTypeCode()).param("c", c.code())
                .param("vi", c.nameVi()).param("en", c.nameEn()).param("p", priority).param("actor", actor)
                .update();
        return defId;
    }

    /** The running version ends where the new one starts (published versions only change valid_to / status). */
    private void closeRunningVersion(UUID tenant, UUID defId, String code, LocalDate validFrom) {
        if (jdbc.sql("""
                        select exists (select 1 from core.workflow_definition_version
                                        where tenant_id = :t and workflow_definition_id = :d and status = 'PUBLISHED'
                                          and valid_from >= :from)""")
                .param("t", tenant).param("d", defId).param("from", validFrom).query(Boolean.class).single()) {
            throw ApiException.conflict("future-version-exists",
                    "A version of " + code + " already starts on or after " + validFrom);
        }
        jdbc.sql("""
                        update core.workflow_definition_version set valid_to = :from, updated_by = :actor
                         where tenant_id = :t and workflow_definition_id = :d and status = 'PUBLISHED'
                           and (valid_to is null or valid_to > :from)""")
                .param("from", validFrom).param("actor", TenantContext.current().userAccountId())
                .param("t", tenant).param("d", defId).update();
    }

    private void insertVersion(UUID tenant, UUID defId, UUID versionId, DefinitionContent c, String status,
            LocalDate validFrom) {
        int versionNo = jdbc.sql("""
                        select coalesce(max(version_no), 0) + 1 from core.workflow_definition_version
                         where tenant_id = :t and workflow_definition_id = :d""")
                .param("t", tenant).param("d", defId).query(Integer.class).single();
        jdbc.sql("""
                        insert into core.workflow_definition_version (tenant_id, id, workflow_definition_id, version_no,
                               status, conditions, steps, on_resolver_failure, reresolve_on_org_change, valid_from,
                               created_by, updated_by)
                        values (:t, :id, :d, :n, :status, cast(:cond as jsonb), cast(:steps as jsonb), :fallback, :rr,
                                :from, :actor, :actor)""")
                .param("t", tenant).param("id", versionId).param("d", defId).param("n", versionNo)
                .param("status", status).param("cond", json.write(c.conditions())).param("steps", json.write(c.steps()))
                .param("fallback", c.onResolverFailure()).param("rr", c.reresolveOnOrgChange())
                .param("from", validFrom).param("actor", TenantContext.current().userAccountId())
                .update();
    }

    private void markPublished(UUID tenant, UUID versionId, DefinitionContent c, LocalDate validFrom) {
        String stepsJson = json.write(c.steps());
        String conditionsJson = json.write(c.conditions());
        jdbc.sql("""
                        update core.workflow_definition_version
                           set status = 'PUBLISHED', valid_from = :from, published_at = now(), published_by = :actor,
                               content_sha256 = :sha, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("from", validFrom).param("actor", TenantContext.current().userAccountId())
                .param("sha", sha256(conditionsJson + "\n" + stepsJson + "\n" + c.onResolverFailure() + "\n"
                        + c.reresolveOnOrgChange()))
                .param("t", tenant).param("id", versionId).update();
    }

    /** A sample request for the designer's preview: who would approve it with these steps today. */
    public record PreviewRequest(String processTypeCode, List<StepTemplate> steps, String onResolverFailure,
            UUID requesterUserId, UUID legalEntityId, UUID orgUnitId, UUID locationId, UUID employeeCategoryId,
            Map<String, Object> conditionValues) {
    }

    public record PreviewResult(List<ApproverChainResolver.ResolvedStep> chain, Map<UUID, String> userNames,
            String error) {
    }

    /** Resolves {@code steps} for a sample request without starting anything (BR-CORE-051 designer). */
    @Transactional(readOnly = true)
    public PreviewResult preview(PreviewRequest p) {
        String fallback = p.onResolverFailure() == null ? "ESCALATE_UP" : p.onResolverFailure();
        validate(Conditions.none(), p.steps(), fallback, processType(p.processTypeCode()));
        StartRequest r = new StartRequest(p.processTypeCode(), "preview", UUID.randomUUID(), null, "preview", null,
                null, p.legalEntityId(), p.orgUnitId(), p.locationId(), p.employeeCategoryId(), Map.of(),
                p.conditionValues(), Map.of());
        UUID requester = p.requesterUserId() == null ? TenantContext.current().userAccountId() : p.requesterUserId();
        try {
            List<ApproverChainResolver.ResolvedStep> chain = resolver.resolve(p.steps(), fallback, r, requester,
                    clock.today());
            Set<UUID> ids = new HashSet<>();
            chain.forEach(s -> {
                ids.addAll(s.approvers());
                s.branches().forEach(b -> b.steps().forEach(bs -> ids.addAll(bs.approvers())));
            });
            Map<UUID, String> names = new LinkedHashMap<>();
            if (!ids.isEmpty()) {
                jdbc.sql("""
                                select id, coalesce(display_name, login) from core.user_account
                                 where tenant_id = :t and id in (:ids)""")
                        .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(ids))
                        .query(rs -> {
                            names.put(rs.getObject(1, UUID.class), rs.getString(2));
                        });
            }
            return new PreviewResult(chain, names, null);
        } catch (ApiException e) {
            return new PreviewResult(List.of(), Map.of(), e.code() + ": " + e.getMessage());
        }
    }

    /** Materialises the process type's vendor default for this tenant if it has no definition (US-CORE-051). */
    @Transactional
    public void ensureVendorDefinition(String processTypeCode) {
        UUID tenant = TenantContext.current().tenantId();
        boolean hasOwn = jdbc.sql("""
                        select exists (select 1 from core.workflow_definition where tenant_id = :t and process_type_code = :p)""")
                .param("t", tenant).param("p", processTypeCode).query(Boolean.class).single();
        if (hasOwn) {
            return;
        }
        processTypes.declared(processTypeCode).filter(d -> !d.def().defaultSteps().isEmpty()).ifPresent(d ->
                publish(processTypeCode, "VENDOR." + processTypeCode, d.def().nameVi(), d.def().nameEn(), 1000,
                        Conditions.none(), d.def().defaultSteps(), "ESCALATE_UP", LocalDate.of(1900, 1, 1)));
    }

    // ------------------------------------------------------------------------------------ reads

    public record ProcessTypeView(String code, String ownerModule, String nameVi, String nameEn,
            List<String> conditionFields, List<String> allowedActions, boolean allowsAutoApprove,
            boolean requiresStepUp, boolean active, boolean hasVendorDefault, boolean allowsSelfApproval,
            String approvalPermission) {
    }

    /** The registry of process types (US-CORE-050 AC: visible to support). */
    @Transactional(readOnly = true)
    public List<ProcessTypeView> processTypes() {
        return jdbc.sql("""
                        select process_type_code, owner_module, name_vi, name_en, condition_fields::text, allowed_actions,
                               allows_auto_approve, requires_step_up, is_active, allows_self_approval,
                               approval_permission
                          from core.process_type order by process_type_code""")
                .query((rs, n) -> new ProcessTypeView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        json.listOfStrings(rs.getString(5)), List.of((String[]) rs.getArray(6).getArray()),
                        rs.getBoolean(7), rs.getBoolean(8), rs.getBoolean(9),
                        processTypes.declared(rs.getString(1)).map(d -> !d.def().defaultSteps().isEmpty())
                                .orElse(false), rs.getBoolean(10), rs.getString(11)))
                .list();
    }

    @Transactional(readOnly = true)
    public List<DefinitionView> list(String processTypeCode) {
        return jdbc.sql("""
                        select id from core.workflow_definition where tenant_id = :t
                           and (cast(:p as text) is null or process_type_code = :p) order by process_type_code, code""")
                .param("t", TenantContext.current().tenantId()).param("p", processTypeCode)
                .query(UUID.class).list().stream().map(this::get).toList();
    }

    @Transactional(readOnly = true)
    public DefinitionView get(UUID id) {
        UUID tenant = TenantContext.current().tenantId();
        List<VersionView> versions = jdbc.sql("""
                        select id, version_no, status, valid_from, valid_to, conditions::text, steps::text,
                               on_resolver_failure, reresolve_on_org_change, published_at
                          from core.workflow_definition_version where tenant_id = :t and workflow_definition_id = :d
                         order by version_no""")
                .param("t", tenant).param("d", id)
                .query((rs, n) -> new VersionView(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), conditions(rs.getString(6)),
                        json.steps(rs.getString(7)), rs.getString(8), rs.getBoolean(9),
                        rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant()))
                .list();
        return jdbc.sql("""
                        select id, process_type_code, code, name_vi, name_en, match_priority, status
                          from core.workflow_definition where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id)
                .query((rs, n) -> new DefinitionView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6), rs.getString(7), versions))
                .optional().orElseThrow(() -> ApiException.notFound("Workflow definition", id));
    }

    // ------------------------------------------------------------------------------------ matching

    /** The most specific published version matching {@code r} on {@code date}. */
    @Transactional(readOnly = true)
    public Optional<Selected> match(StartRequest r, LocalDate date) {
        UUID tenant = TenantContext.current().tenantId();
        record Candidate(UUID versionId, String code, int priority, Conditions conditions, String steps,
                String fallback) {
        }
        List<Candidate> candidates = jdbc.sql("""
                        select v.id, d.code, d.match_priority, v.conditions::text, v.steps::text, v.on_resolver_failure
                          from core.workflow_definition d
                          join core.workflow_definition_version v
                            on v.tenant_id = d.tenant_id and v.workflow_definition_id = d.id
                         where d.tenant_id = :t and d.process_type_code = :p and d.status = 'ACTIVE'
                           and v.status = 'PUBLISHED' and v.valid_during @> cast(:d as date)""")
                .param("t", tenant).param("p", r.processTypeCode()).param("d", date)
                .query((rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                        conditions(rs.getString(4)), rs.getString(5), rs.getString(6)))
                .list();
        return candidates.stream()
                .filter(c -> matches(tenant, c.conditions(), r, date))
                .min(Comparator.comparingInt((Candidate c) -> -c.conditions().specificity())
                        .thenComparingInt(Candidate::priority).thenComparing(Candidate::code))
                .map(c -> new Selected(c.versionId(), c.code(), json.steps(c.steps()), c.fallback()));
    }

    private boolean matches(UUID tenant, Conditions c, StartRequest r, LocalDate date) {
        if (!c.legalEntityIds().isEmpty() && !c.legalEntityIds().contains(r.legalEntityId())) {
            return false;
        }
        if (!c.locationIds().isEmpty() && !c.locationIds().contains(r.locationId())) {
            return false;
        }
        if (!c.employeeCategoryIds().isEmpty() && !c.employeeCategoryIds().contains(r.employeeCategoryId())) {
            return false;
        }
        if (!c.gradeIds().isEmpty()) {
            Object grade = r.conditionValues().get("gradeId");
            if (grade == null || c.gradeIds().stream().noneMatch(g -> g.toString().equals(String.valueOf(grade)))) {
                return false;
            }
        }
        if (!StepCondition.all(c.rules(), ApproverChainResolver.conditionContext(r))) {
            return false;
        }
        for (Map.Entry<String, List<String>> f : c.fields().entrySet()) {
            Object value = r.conditionValues().get(f.getKey());
            if (value == null || !f.getValue().contains(String.valueOf(value))) {
                return false;
            }
        }
        if (!c.orgUnitIds().isEmpty()) {
            // the request's org unit lies in the subtree of one of the listed units on that date
            return r.orgUnitId() != null && jdbc.sql("""
                            select exists (select 1 from core.org_unit_version u
                                             join core.org_unit_version a
                                               on a.tenant_id = u.tenant_id and u.path <@ a.path
                                              and a.valid_during @> cast(:d as date)
                                            where u.tenant_id = :t and u.org_unit_id = :unit
                                              and u.valid_during @> cast(:d as date) and a.org_unit_id in (:roots))""")
                    .param("t", tenant).param("unit", r.orgUnitId()).param("d", date)
                    .param("roots", List.copyOf(c.orgUnitIds())).query(Boolean.class).single();
        }
        return true;
    }

    // ------------------------------------------------------------------------------------ validation

    /** What validation needs to know about a process type. */
    record ProcessTypeInfo(String code, List<String> conditionFields, boolean allowsAutoApprove) {
    }

    private ProcessTypeInfo processType(String processTypeCode) {
        return jdbc.sql("""
                        select condition_fields::text, allows_auto_approve from core.process_type
                         where process_type_code = :p and is_active""")
                .param("p", processTypeCode)
                .query((rs, n) -> new ProcessTypeInfo(processTypeCode, json.listOfStrings(rs.getString(1)),
                        rs.getBoolean(2)))
                .optional()
                .orElseThrow(() -> ApiException.unprocessable("unknown-process-type",
                        "Process type " + processTypeCode + " is not registered or inactive"));
    }

    /** Longest SLA a step may have (working hours, i.e. about one working year). */
    static final int MAX_SLA_HOURS = 2000;

    /**
     * The rules a definition must follow (BR-CORE-051/053/057), checked when a draft is saved and when it is
     * published: unique step and branch keys, resolver parameters, PARALLEL steps with at least two non-empty branches
     * of non-parallel steps, conditions on known fields with fitting values, SLA / reminders / breach action
     * consistent, AUTO_APPROVE only for process types that allow it.
     */
    static void validate(Conditions c, List<StepTemplate> steps, String fallback, ProcessTypeInfo pt) {
        if (steps == null || steps.isEmpty()) {
            throw ApiException.unprocessable("invalid-steps", "A definition needs at least one step");
        }
        Set<String> keys = new HashSet<>();
        for (StepTemplate s : steps) {
            validateStep(s, keys, pt, false);
        }
        if (!List.of("SKIP", "ESCALATE_UP", "LE_HR_ADMIN", "FAIL").contains(fallback)) {
            throw ApiException.unprocessable("invalid-fallback", "onResolverFailure must be SKIP, ESCALATE_UP, "
                    + "LE_HR_ADMIN or FAIL");
        }
        List<String> unknown = new ArrayList<>(c.fields().keySet());
        unknown.removeAll(pt.conditionFields());
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("unknown-condition-field",
                    "Not condition fields of the process type: " + unknown, Map.of("fields", unknown));
        }
        validateConditions(c.rules(), pt, "conditions");
    }

    private static void validateStep(StepTemplate s, Set<String> keys, ProcessTypeInfo pt, boolean inBranch) {
        if (!keys.add(s.stepKey())) {
            throw ApiException.unprocessable("invalid-steps", "Duplicate step key " + s.stepKey());
        }
        if (s.stepType() == StepType.PARALLEL) {
            if (inBranch) {
                throw ApiException.unprocessable("invalid-steps",
                        "Step " + s.stepKey() + ": parallel steps cannot be nested in a branch");
            }
            if (s.branches().size() < 2) {
                throw ApiException.unprocessable("invalid-steps",
                        "Step " + s.stepKey() + ": a parallel step needs at least two branches");
            }
            if (s.slaHours() != null) {
                throw ApiException.unprocessable("invalid-steps",
                        "Step " + s.stepKey() + ": set the SLA on the branch steps, not on the parallel step");
            }
            for (StepTemplate.Branch b : s.branches()) {
                if (!keys.add("branch:" + b.branchKey())) {
                    throw ApiException.unprocessable("invalid-steps", "Duplicate branch key " + b.branchKey());
                }
                if (b.steps().isEmpty()) {
                    throw ApiException.unprocessable("invalid-steps",
                            "Step " + s.stepKey() + ": branch " + b.branchKey() + " has no step");
                }
                for (StepTemplate bs : b.steps()) {
                    validateStep(bs, keys, pt, true);
                }
            }
        } else {
            if (!s.branches().isEmpty()) {
                throw ApiException.unprocessable("invalid-steps",
                        "Step " + s.stepKey() + ": only a parallel step has branches");
            }
            for (ApproverResolver res : s.allResolvers()) {
                String missing = switch (res.type()) {
                    case MANAGER_N_UP -> res.params().containsKey("levels") ? null : "levels";
                    case ORG_UNIT_MANAGER -> res.params().containsKey("orgUnitId") ? null : "orgUnitId";
                    case ROLE_IN_SCOPE -> res.params().containsKey("roleCode") ? null : "roleCode";
                    case USER -> res.params().containsKey("userId") ? null : "userId";
                    case REQUEST_FIELD -> res.params().containsKey("field") ? null : "field";
                    case POSITION_HOLDER -> res.params().containsKey("positionId") ? null : "positionId";
                    default -> null;
                };
                if (missing != null) {
                    throw ApiException.unprocessable("invalid-steps",
                            "Step " + s.stepKey() + ": resolver " + res.type() + " needs parameter " + missing);
                }
                if (res.type() == ApproverResolver.Type.MANAGER_N_UP) {
                    BigDecimalCheck.positiveInt(res.params().get("levels"), "Step " + s.stepKey() + ": levels");
                }
            }
        }
        validateConditions(s.skipIf(), pt, "step " + s.stepKey() + " skipIf");
        validateSla(s);
        if (s.onBreach() == BreachAction.AUTO_APPROVE && !pt.allowsAutoApprove()) {
            throw ApiException.unprocessable("auto-approve-not-allowed",
                    "Process type " + pt.code() + " does not allow automatic approval on SLA breach");
        }
    }

    private static void validateSla(StepTemplate s) {
        if (s.stepType() == StepType.FYI && (s.slaHours() != null || !s.reminderHours().isEmpty())) {
            throw ApiException.unprocessable("invalid-sla", "Step " + s.stepKey() + ": an FYI step has no SLA");
        }
        if (s.slaHours() == null) {
            if (!s.reminderHours().isEmpty() || s.onBreach() != BreachAction.NONE) {
                throw ApiException.unprocessable("invalid-sla",
                        "Step " + s.stepKey() + ": reminders and a breach action need an SLA");
            }
            return;
        }
        if (s.slaHours() < 1 || s.slaHours() > MAX_SLA_HOURS) {
            throw ApiException.unprocessable("invalid-sla",
                    "Step " + s.stepKey() + ": the SLA is 1.." + MAX_SLA_HOURS + " working hours");
        }
        int last = 0;
        for (Integer h : s.reminderHours()) {
            if (h == null || h <= last || h >= s.slaHours()) {
                throw ApiException.unprocessable("invalid-sla", "Step " + s.stepKey()
                        + ": reminders must be ascending working hours below the SLA");
            }
            last = h;
        }
        if (s.reminderHours().size() > 5) {
            throw ApiException.unprocessable("invalid-sla", "Step " + s.stepKey() + ": at most 5 reminders");
        }
    }

    private static void validateConditions(List<StepCondition> conditions, ProcessTypeInfo pt, String where) {
        for (StepCondition c : conditions) {
            if (!pt.conditionFields().contains(c.field()) && !StepCondition.BUILT_IN.contains(c.field())) {
                throw ApiException.unprocessable("unknown-condition-field",
                        where + ": " + c.field() + " is not a condition field of the process type",
                        Map.of("fields", List.of(c.field())));
            }
            boolean ok = switch (c.op()) {
                case EMPTY, NOT_EMPTY -> c.values().isEmpty();
                case IN, NOT_IN -> !c.values().isEmpty();
                default -> c.values().size() == 1;
            };
            if (!ok) {
                throw ApiException.unprocessable("invalid-condition",
                        where + ": " + c.field() + " " + c.op() + " has the wrong number of values");
            }
        }
    }

    /** Small numeric checks for resolver parameters. */
    private static final class BigDecimalCheck {

        private BigDecimalCheck() {
        }

        static void positiveInt(String value, String what) {
            try {
                if (Integer.parseInt(value) < 1) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                throw ApiException.unprocessable("invalid-steps", what + " must be a positive whole number");
            }
        }
    }

    private Conditions conditions(String value) {
        Map<String, Object> m = json.map(value);
        List<StepCondition> rules = new ArrayList<>();
        if (m.get("rules") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> r) {
                    List<String> values = r.get("values") instanceof List<?> v
                            ? v.stream().map(String::valueOf).toList() : List.of();
                    rules.add(new StepCondition(String.valueOf(r.get("field")),
                            StepCondition.Op.valueOf(String.valueOf(r.get("op"))), values));
                }
            }
        }
        return new Conditions(uuids(m.get("legalEntityIds")), uuids(m.get("orgUnitIds")), uuids(m.get("locationIds")),
                uuids(m.get("employeeCategoryIds")), fieldMap(m.get("fields")), uuids(m.get("gradeIds")), rules);
    }

    private static Set<UUID> uuids(Object o) {
        Set<UUID> out = new HashSet<>();
        if (o instanceof List<?> list) {
            list.forEach(x -> out.add(UUID.fromString(String.valueOf(x))));
        }
        return out;
    }

    private static Map<String, List<String>> fieldMap(Object o) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> map) {
            map.forEach((k, v) -> out.put(String.valueOf(k),
                    v instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(String.valueOf(v))));
        }
        return out;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
