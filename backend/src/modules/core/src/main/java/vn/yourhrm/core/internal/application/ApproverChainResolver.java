package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.PositionHolders;
import vn.yourhrm.core.api.SegregationOfDuties.Rule;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.core.internal.infra.AuthorisationQueries;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.StepCondition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.StepTemplate.StepType;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Resolves the whole approver chain at submit (BR-CORE-052, US-CORE-053; snapshot per BR-CORE-058), with the
 * organisation as of the submit date. Every step records how it was resolved and why ({@code reason}).
 *
 * <p>Fallback (BR-CORE-056, US-CORE-056): when a step yields nobody usable (no one found, inactive, or only the
 * requester / the subject), the definition's {@code on_resolver_failure} applies: SKIP the step, ESCALATE_UP to the
 * next manager above the step's level, LE_HR_ADMIN (holders of the HR Admin role covering the request), or FAIL the
 * submit. A SINGLE / ANY_OF step whose approvers equal the previous such step's is skipped (duplicate approver).
 *
 * <p>Phase 2 (BR-CORE-053): a step whose {@code skipIf} conditions all hold is skipped ("condition"); the approvers of
 * a step are the union of its resolvers; a PARALLEL step resolves each branch as its own little chain (duplicate
 * approvers are checked inside a branch only) and is skipped when every branch step is.
 */
@Component
public class ApproverChainResolver {

    private final JdbcClient jdbc;
    private final AuthorisationQueries queries;
    private final CoreAuthorizationService authorization;
    private final ObjectProvider<PositionHolders> positionHolders;
    private final SodService sod;

    public ApproverChainResolver(JdbcClient jdbc, AuthorisationQueries queries,
            CoreAuthorizationService authorization, ObjectProvider<PositionHolders> positionHolders, SodService sod) {
        this.positionHolders = positionHolders;
        this.sod = sod;
        this.jdbc = jdbc;
        this.queries = queries;
        this.authorization = authorization;
    }

    /**
     * One resolved step of the chain snapshot. {@code via}: RESOLVER, FALLBACK or SKIPPED. A PARALLEL step has no
     * approvers of its own; its {@code branches} hold the resolved branch steps.
     */
    public record ResolvedStep(int stepNo, String stepKey, String nameVi, String nameEn, List<UUID> approvers,
            String via, String reason, boolean allowReturn, String stepType, List<ResolvedBranch> branches,
            Integer slaHours, List<Integer> reminderHours, String onBreach, String permission) {

        public ResolvedStep {
            approvers = approvers == null ? List.of() : List.copyOf(approvers);
            stepType = stepType == null ? StepType.SINGLE.name() : stepType;
            branches = branches == null ? List.of() : List.copyOf(branches);
            reminderHours = reminderHours == null ? List.of() : List.copyOf(reminderHours);
            onBreach = onBreach == null ? StepTemplate.BreachAction.NONE.name() : onBreach;
        }

        public boolean skipped() {
            return "SKIPPED".equals(via);
        }

        public boolean parallel() {
            return StepType.PARALLEL.name().equals(stepType);
        }

        public boolean fyi() {
            return StepType.FYI.name().equals(stepType);
        }

        public boolean allOf() {
            return StepType.ALL_OF.name().equals(stepType);
        }

        public Optional<ResolvedBranch> branch(String key) {
            return branches.stream().filter(b -> b.branchKey().equals(key)).findFirst();
        }

        ResolvedStep withApprovers(List<UUID> users, String newVia, String newReason) {
            return new ResolvedStep(stepNo, stepKey, nameVi, nameEn, users, newVia, newReason, allowReturn, stepType,
                    branches, slaHours, reminderHours, onBreach, permission);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stepNo", stepNo);
            m.put("stepKey", stepKey);
            m.put("nameVi", nameVi);
            m.put("nameEn", nameEn);
            m.put("approvers", approvers.stream().map(UUID::toString).toList());
            m.put("via", via);
            m.put("reason", reason);
            m.put("allowReturn", allowReturn);
            m.put("stepType", stepType);
            if (!branches.isEmpty()) {
                m.put("branches", branches.stream().map(ResolvedBranch::toMap).toList());
            }
            if (slaHours != null) {
                m.put("slaHours", slaHours);
                m.put("reminderHours", reminderHours);
                m.put("onBreach", onBreach);
            }
            if (permission != null) {
                m.put("permission", permission);
            }
            return m;
        }

        @SuppressWarnings("unchecked")
        static ResolvedStep fromMap(Map<String, Object> m) {
            List<ResolvedBranch> branches = m.get("branches") instanceof List<?> l
                    ? l.stream().map(b -> ResolvedBranch.fromMap((Map<String, Object>) b)).toList() : List.of();
            List<Integer> reminders = m.get("reminderHours") instanceof List<?> r
                    ? r.stream().map(x -> ((Number) x).intValue()).toList() : List.of();
            return new ResolvedStep(((Number) m.get("stepNo")).intValue(), (String) m.get("stepKey"),
                    (String) m.get("nameVi"), (String) m.get("nameEn"),
                    ((List<Object>) m.get("approvers")).stream().map(o -> UUID.fromString(String.valueOf(o))).toList(),
                    (String) m.get("via"), (String) m.get("reason"), Boolean.TRUE.equals(m.get("allowReturn")),
                    (String) m.get("stepType"), branches,
                    m.get("slaHours") == null ? null : ((Number) m.get("slaHours")).intValue(), reminders,
                    (String) m.get("onBreach"), (String) m.get("permission"));
        }
    }

    /** One branch of a resolved PARALLEL step; its steps are numbered 1..n inside the branch. */
    public record ResolvedBranch(String branchKey, String nameVi, String nameEn, List<ResolvedStep> steps) {

        public ResolvedBranch {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }

        boolean allSkipped() {
            return steps.stream().allMatch(ResolvedStep::skipped);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("branchKey", branchKey);
            m.put("nameVi", nameVi);
            m.put("nameEn", nameEn);
            m.put("steps", steps.stream().map(ResolvedStep::toMap).toList());
            return m;
        }

        @SuppressWarnings("unchecked")
        static ResolvedBranch fromMap(Map<String, Object> m) {
            return new ResolvedBranch((String) m.get("branchKey"), (String) m.get("nameVi"), (String) m.get("nameEn"),
                    ((List<Object>) m.get("steps")).stream().map(s -> ResolvedStep.fromMap((Map<String, Object>) s))
                            .toList());
        }
    }

    /** The values conditions are evaluated on: the request's condition values plus its built-in attributes. */
    public static Map<String, Object> conditionContext(StartRequest r) {
        Map<String, Object> m = new HashMap<>(r.conditionValues());
        putIfPresent(m, "legalEntityId", r.legalEntityId());
        putIfPresent(m, "orgUnitId", r.orgUnitId());
        putIfPresent(m, "locationId", r.locationId());
        putIfPresent(m, "employeeCategoryId", r.employeeCategoryId());
        return m;
    }

    private static void putIfPresent(Map<String, Object> m, String key, Object value) {
        if (value != null) {
            m.put(key, value.toString());
        }
    }

    /** Resolution state shared by the steps of one chain. */
    private record Ctx(UUID tenant, StartRequest request, Set<UUID> excluded, List<UUID> managerChain,
            Map<String, Object> values, String onFailure, LocalDate date, UUID selfApprover,
            String defaultPermission, List<Rule> sameActorRules) {
    }

    /** {@code via} of a step the requester approves at once (process type with self-approval, CORE-P2-01/02). */
    public static final String VIA_SELF = "SELF";

    public List<ResolvedStep> resolve(List<StepTemplate> steps, String onFailure, StartRequest r, UUID requester,
            LocalDate date) {
        UUID tenant = TenantContext.current().tenantId();
        Set<UUID> excluded = new LinkedHashSet<>();
        if (requester != null) {
            excluded.add(requester);
        }
        if (r.onBehalfOfUserId() != null) {
            excluded.add(r.onBehalfOfUserId());
        }
        // CORE-P2-01/02: on a self-approval type the requester (never a proxy submitter) may be their own approver
        UUID self = requester != null && allowsSelfApproval(r.processTypeCode()) ? requester : null;
        String permission = approvalPermission(r.processTypeCode());
        Ctx ctx = new Ctx(tenant, r, excluded, managerChain(tenant, r.orgUnitId(), excluded, date),
                conditionContext(r), onFailure, date, self, permission,
                permission == null && steps.stream().noneMatch(ApproverChainResolver::declaresPermission) ? List.of()
                        : sod.sameActorRules(r.processTypeCode()));
        return resolveSequence(ctx, steps);
    }

    private List<ResolvedStep> resolveSequence(Ctx ctx, List<StepTemplate> steps) {
        List<ResolvedStep> out = new ArrayList<>();
        List<UUID> previous = List.of();
        String previousPermission = null;
        int stepNo = 0;
        for (StepTemplate s : steps) {
            stepNo++;
            ResolvedStep step = resolveStep(ctx, s, stepNo);
            boolean dedupe = (s.stepType() == StepType.SINGLE || s.stepType() == StepType.ANY_OF)
                    && !VIA_SELF.equals(step.via());
            if (!step.skipped() && dedupe) {
                // CORE-P2-16: never fold a step into the previous one when SoD bars one person from doing both
                if (step.approvers().equals(previous)
                        && !SodService.barred(ctx.sameActorRules(), previousPermission, step.permission())) {
                    step = step.withApprovers(step.approvers(), "SKIPPED",
                            step.reason() + "; same approver as the previous step");
                } else {
                    previous = step.approvers();
                    previousPermission = step.permission();
                }
            }
            out.add(step);
        }
        return out;
    }

    private ResolvedStep resolveStep(Ctx ctx, StepTemplate s, int stepNo) {
        String type = s.stepType().name();
        String permission = s.permission() != null ? s.permission() : ctx.defaultPermission();
        ResolvedStep base = new ResolvedStep(stepNo, s.stepKey(), s.nameVi(), s.nameEn(), List.of(), "RESOLVER", null,
                s.allowReturn(), type, List.of(), s.slaHours(), s.reminderHours(), s.onBreach().name(), permission);
        if (!s.skipIf().isEmpty() && StepCondition.all(s.skipIf(), ctx.values())) {
            return base.withApprovers(List.of(), "SKIPPED", "condition: " + describe(s.skipIf()));
        }
        if (s.stepType() == StepType.PARALLEL) {
            List<ResolvedBranch> branches = s.branches().stream().map(b -> new ResolvedBranch(b.branchKey(),
                    b.nameVi(), b.nameEn(), resolveSequence(ctx, b.steps()))).toList();
            boolean none = branches.stream().allMatch(ResolvedBranch::allSkipped);
            return new ResolvedStep(stepNo, s.stepKey(), s.nameVi(), s.nameEn(), List.of(),
                    none ? "SKIPPED" : "RESOLVER", none ? "every branch step was skipped" : "parallel branches",
                    s.allowReturn(), type, branches, s.slaHours(), s.reminderHours(), s.onBreach().name(), null);
        }
        List<UUID> found = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        int level = 0;
        for (ApproverResolver res : s.allResolvers()) {
            Found f = find(ctx.tenant(), res, s.stepKey(), ctx.request(), ctx.managerChain(), ctx.date());
            f.users().stream().filter(u -> !found.contains(u)).forEach(found::add);
            reasons.add(res.type() + ": " + f.reason());
            level = Math.max(level, levelOf(res));
        }
        if (ctx.selfApprover() != null && s.stepType() != StepType.FYI && found.contains(ctx.selfApprover())
                && queries.mayAccess(ctx.tenant(), ctx.selfApprover())) {
            return base.withApprovers(List.of(ctx.selfApprover()), VIA_SELF,
                    String.join(" + ", reasons) + "; the requester is an approver: self-approval");
        }
        List<UUID> usable = found.stream().filter(u -> !ctx.excluded().contains(u))
                .filter(u -> queries.mayAccess(ctx.tenant(), u)).distinct().toList();
        String reason = String.join(" + ", reasons);
        if (!usable.isEmpty()) {
            return base.withApprovers(usable, "RESOLVER", reason);
        }
        String why = found.isEmpty() ? "nobody found" : "only the requester / subject or inactive users " + found;
        String onFailure = ctx.onFailure();
        switch (onFailure) {
            case "SKIP" -> {
                return base.withApprovers(List.of(), "SKIPPED", reason + "; " + why + "; fallback SKIP");
            }
            case "ESCALATE_UP" -> {
                usable = escalate(ctx.tenant(), ctx.managerChain(), level);
                reason = reason + "; " + why + "; fallback ESCALATE_UP";
            }
            case "LE_HR_ADMIN" -> {
                usable = authorization.usersWithRoleCovering(SystemRoleCodes.HR_ADMIN, target(ctx.request()),
                        ctx.date()).stream().filter(u -> !ctx.excluded().contains(u)).toList();
                reason = reason + "; " + why + "; fallback LE_HR_ADMIN";
            }
            default -> {
                // FAIL
            }
        }
        if (usable.isEmpty()) {
            throw ApiException.unprocessable("approver-unresolved", "Step " + s.stepKey()
                    + " has no usable approver (" + why + ") and the fallback " + onFailure + " found none");
        }
        return base.withApprovers(usable, "FALLBACK", reason);
    }

    private static boolean declaresPermission(StepTemplate s) {
        return s.permission() != null || s.branches().stream().flatMap(b -> b.steps().stream())
                .anyMatch(ApproverChainResolver::declaresPermission);
    }

    /** The process type's approval permission (CORE-P2-16), or {@code null}. */
    private String approvalPermission(String processTypeCode) {
        return jdbc.sql("select approval_permission from core.process_type where process_type_code = :c")
                .param("c", processTypeCode).query((rs, n) -> rs.getString(1)).optional().orElse(null);
    }

    /**
     * CORE-P2-16: the step's own approvers were all kept out by SoD SAME_ACTOR when it opened; applies the
     * definition's fallback ({@code onFailure}) at that moment. Returns the replacement approvers (empty for SKIP);
     * throws 422 {@code sod-approver-unresolved} for FAIL or when the fallback finds nobody.
     *
     * @param excluded the requester (and proxy) plus the approvers SoD keeps out
     */
    public List<UUID> sodFallback(ResolvedStep slot, String onFailure, UUID orgUnitId, AuthorizationTarget target,
            Set<UUID> excluded, Set<UUID> requesterSide, LocalDate date) {
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> usable = switch (onFailure == null ? "FAIL" : onFailure) {
            case "SKIP" -> List.of();
            case "ESCALATE_UP" -> {
                List<UUID> chain = managerChain(tenant, orgUnitId, requesterSide, date);
                int above = -1;
                for (UUID a : slot.approvers()) {
                    above = Math.max(above, chain.indexOf(a));
                }
                List<UUID> out = new ArrayList<>();
                for (int i = above + 1; i < chain.size() && out.isEmpty(); i++) {
                    UUID m = chain.get(i);
                    if (!excluded.contains(m) && queries.mayAccess(tenant, m)) {
                        out.add(m);
                    }
                }
                yield out;
            }
            case "LE_HR_ADMIN" -> authorization.usersWithRoleCovering(SystemRoleCodes.HR_ADMIN, target, date).stream()
                    .filter(u -> !excluded.contains(u)).filter(u -> queries.mayAccess(tenant, u)).toList();
            default -> null;
        };
        if (usable == null || (usable.isEmpty() && !"SKIP".equals(onFailure))) {
            throw ApiException.unprocessable("sod-approver-unresolved", "Step " + slot.stepKey() + ": every approver "
                    + "acted on an earlier step with a permission that a segregation-of-duties rule bars from "
                    + "being combined with " + slot.permission() + ", and the fallback " + onFailure + " found nobody");
        }
        return usable;
    }

    private boolean allowsSelfApproval(String processTypeCode) {
        return jdbc.sql("select allows_self_approval from core.process_type where process_type_code = :c")
                .param("c", processTypeCode).query(Boolean.class).optional().orElse(false);
    }

    private static String describe(List<StepCondition> conditions) {
        return String.join(" and ", conditions.stream().map(c -> c.field() + " " + c.op() + " " + c.values()).toList());
    }

    /**
     * Managers above {@code user} in the request's manager chain (as of {@code date}), for SLA escalation: the
     * managers after {@code user} when {@code user} is in the chain, else the whole chain.
     */
    public List<UUID> managersAbove(UUID orgUnitId, UUID user, Set<UUID> excluded, LocalDate date) {
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> chain = managerChain(tenant, orgUnitId, excluded, date);
        int at = chain.indexOf(user);
        List<UUID> above = at < 0 ? chain : chain.subList(at + 1, chain.size());
        return above.stream().filter(u -> !u.equals(user)).filter(u -> queries.mayAccess(tenant, u)).toList();
    }

    /** HR Admins covering the request's organisation (for SLA reassignment). */
    public List<UUID> hrAdminsCovering(AuthorizationTarget target, LocalDate date) {
        UUID tenant = TenantContext.current().tenantId();
        return authorization.usersWithRoleCovering(SystemRoleCodes.HR_ADMIN, target, date).stream()
                .filter(u -> queries.mayAccess(tenant, u)).toList();
    }

    private record Found(List<UUID> users, String reason) {
    }

    private Found find(UUID tenant, ApproverResolver res, String stepKey, StartRequest r, List<UUID> managerChain,
            LocalDate date) {
        Map<String, String> p = res.params();
        return switch (res.type()) {
            case LINE_MANAGER -> managerChain.isEmpty() ? new Found(List.of(), "no manager above the org unit")
                    : new Found(List.of(managerChain.getFirst()), "manager of the request's unit or nearest ancestor");
            case MANAGER_N_UP -> {
                int n = Integer.parseInt(p.get("levels"));
                yield managerChain.size() < n ? new Found(List.of(), "fewer than " + n + " managers above")
                        : new Found(List.of(managerChain.get(n - 1)), n + " level(s) up");
            }
            case ORG_UNIT_MANAGER -> new Found(manager(tenant, UUID.fromString(p.get("orgUnitId")), date)
                    .map(List::of).orElse(List.of()), "manager of unit " + p.get("orgUnitId"));
            case ROLE_IN_SCOPE -> new Found(authorization.usersWithRoleCovering(p.get("roleCode"), target(r), date),
                    "holders of " + p.get("roleCode") + " covering the request");
            case USER -> new Found(List.of(UUID.fromString(p.get("userId"))), "named user");
            case REQUESTER_PICK -> {
                UUID picked = r.pickedApprovers().get(stepKey);
                if (picked == null) {
                    yield new Found(List.of(), "the requester picked nobody");
                }
                if (p.containsKey("roleCode")
                        && !authorization.usersWithRoleCovering(p.get("roleCode"), target(r), date).contains(picked)) {
                    yield new Found(List.of(), "picked user is not a " + p.get("roleCode") + " covering the request");
                }
                yield new Found(List.of(picked), "picked by the requester");
            }
            case REQUEST_FIELD -> {
                Object v = r.conditionValues().get(p.get("field"));
                yield v == null ? new Found(List.of(), "field " + p.get("field") + " is empty")
                        : new Found(List.of(UUID.fromString(String.valueOf(v))), "request field " + p.get("field"));
            }
            case POSITION_HOLDER -> positionHolders(tenant, UUID.fromString(p.get("positionId")), date);
            case FUNCTIONAL_MANAGER -> new Found(List.of(), "not available (functional managers P3)");
        };
    }

    /**
     * BR-CORE-022..024: the user accounts of the holders of a position on {@code date}, from People's
     * {@link PositionHolders} SPI (no implementation yet: nobody holds a seat, so the step's fallback applies).
     */
    private Found positionHolders(UUID tenant, UUID positionId, LocalDate date) {
        List<UUID> employments = positionHolders.getIfAvailable(() -> PositionHolders.NONE)
                .holders(List.of(positionId), date).getOrDefault(positionId, List.of()).stream()
                .map(PositionHolders.Holder::employmentId).filter(Objects::nonNull).distinct().toList();
        if (employments.isEmpty()) {
            return new Found(List.of(), "position " + positionId + " has no holder");
        }
        List<UUID> users = jdbc.sql("""
                        select id from core.user_account
                         where tenant_id = :t and employment_id in (:e) order by login""")
                .param("t", tenant).param("e", employments).query(UUID.class).list();
        return new Found(users, "holder(s) of position " + positionId);
    }

    /** Distinct managers walking up from {@code orgUnitId}, skipping units without a manager or managed by excluded users. */
    private List<UUID> managerChain(UUID tenant, UUID orgUnitId, Set<UUID> excluded, LocalDate date) {
        List<UUID> chain = new ArrayList<>();
        UUID unit = orgUnitId;
        Set<UUID> seen = new LinkedHashSet<>();
        while (unit != null && seen.add(unit)) {
            record Row(UUID manager, UUID parent) {
            }
            Optional<Row> row = jdbc.sql("""
                            select manager_user_id, parent_id from core.org_unit_version
                             where tenant_id = :t and org_unit_id = :u and valid_during @> cast(:d as date)""")
                    .param("t", tenant).param("u", unit).param("d", date)
                    .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).optional();
            if (row.isEmpty()) {
                break;
            }
            UUID m = row.get().manager();
            if (m != null && !excluded.contains(m) && !chain.contains(m)) {
                chain.add(m);
            }
            unit = row.get().parent();
        }
        return chain;
    }

    private Optional<UUID> manager(UUID tenant, UUID orgUnitId, LocalDate date) {
        return jdbc.sql("""
                        select manager_user_id from core.org_unit_version
                         where tenant_id = :t and org_unit_id = :u and valid_during @> cast(:d as date)
                           and manager_user_id is not null""")
                .param("t", tenant).param("u", orgUnitId).param("d", date).query(UUID.class).optional();
    }

    /** The first usable manager above the step's level in the chain (line manager for non-hierarchical steps). */
    private List<UUID> escalate(UUID tenant, List<UUID> chain, int level) {
        for (int i = level; i < chain.size(); i++) {
            if (queries.mayAccess(tenant, chain.get(i))) {
                return List.of(chain.get(i));
            }
        }
        return List.of();
    }

    private static int levelOf(ApproverResolver res) {
        return switch (res.type()) {
            case LINE_MANAGER -> 1;
            case MANAGER_N_UP -> Integer.parseInt(res.params().get("levels"));
            default -> 0;
        };
    }

    private static AuthorizationTarget target(StartRequest r) {
        if (r.orgUnitId() != null) {
            return new AuthorizationTarget.OrgUnit(r.orgUnitId());
        }
        if (r.legalEntityId() != null) {
            return new AuthorizationTarget.LegalEntity(r.legalEntityId());
        }
        return AuthorizationTarget.tenant();
    }
}
