package vn.yourhrm.saas.internal.application.legal;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.LegalParameterOverridesActivated;
import vn.yourhrm.saas.internal.application.SaasProcessTypes;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.OverrideBounds;
import vn.yourhrm.saas.internal.domain.legal.OverrideBounds.Violation;
import vn.yourhrm.saas.internal.domain.legal.OverrideLevel;
import vn.yourhrm.saas.internal.domain.legal.OverrideRule;
import vn.yourhrm.saas.internal.domain.legal.OverrideSet;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.domain.legal.ParamOverride;
import vn.yourhrm.saas.internal.infra.SaasOutbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.legal.OverrideStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Tenant overrides of legal parameters (BR-SAAS-032, US-SAAS-034, ADR-0010 §4). A tenant admin drafts a full set of
 * overrides (each set replaces the previous one as a whole; the client prefills it from the ACTIVE set), submits it to
 * the Core workflow {@code saas.LEGAL_PARAM_OVERRIDE}, and on approval it becomes the tenant's ACTIVE set with a new
 * {@code override_version}. Only keys the law lets a company depart from ({@code override_rule} ≠ NONE) and only down
 * to the definition's {@code override_scope}; a FLOOR override may not undercut, a CAP override not exceed, the
 * statutory value of the current pack, checked on create, on submit and again on activation.
 */
@Service
public class OverrideSetService {

    static final String SUBJECT_TYPE = "saas.legal_param_override_set";

    /** One override line as entered. {@code value}: a JSON number, string, boolean, object or array. */
    public record LineRequest(String key, UUID legalEntityId, UUID locationId, LocalDate validFrom, LocalDate validTo,
            Object value, String justification, UUID evidenceDocId) {
    }

    public record CreateRequest(List<LineRequest> lines) {
    }

    public record LineView(UUID id, String key, String level, UUID legalEntityId, UUID locationId,
            LocalDate validFrom, LocalDate validTo, Object value, String justification, UUID evidenceDocId) {
    }

    public record SetView(UUID id, int overrideVersion, String status, UUID checkedAgainstPackId,
            UUID workflowInstanceId, Instant activatedAt, Instant createdAt, UUID createdBy, int lineCount,
            List<LineView> lines) {
    }

    private final OverrideStore store;
    private final LegalParameterResolver resolver;
    private final WorkflowService workflow;
    private final SaasOutbox outbox;

    public OverrideSetService(OverrideStore store, LegalParameterResolver resolver, WorkflowService workflow,
            SaasOutbox outbox) {
        this.store = store;
        this.resolver = resolver;
        this.workflow = workflow;
        this.outbox = outbox;
    }

    @SaasTransactional(readOnly = true)
    public List<SetView> list() {
        return store.sets().stream().map(s -> view(s, store.lines(s.id()), false)).toList();
    }

    @SaasTransactional(readOnly = true)
    public SetView get(UUID id) {
        OverrideSet s = store.find(id, false).orElseThrow(() -> ApiException.notFound("override set", id));
        return view(s, store.lines(id), true);
    }

    /** A new DRAFT set with its lines; the lines are checked now and never change afterwards. */
    @SaasTransactional
    public SetView create(CreateRequest r) {
        TenantContext ctx = TenantContext.current();
        if (r == null || r.lines() == null) {
            throw ApiException.unprocessable("lines-required", "An override set needs its list of lines (it may be"
                    + " empty, to end every override)");
        }
        List<ParamOverride> lines = new ArrayList<>();
        Map<String, Object> problems = new LinkedHashMap<>();
        for (int i = 0; i < r.lines().size(); i++) {
            try {
                lines.add(line(r.lines().get(i)));
            } catch (ApiException e) {
                problems.put("lines[" + i + "]", Map.of("code", e.code(), "message", e.getMessage()));
            }
        }
        if (!problems.isEmpty()) {
            throw ApiException.unprocessable("invalid-override", "Some override lines are invalid",
                    Map.of("errors", problems));
        }
        requireWithinBounds(lines);
        UUID id = store.insertSet(ctx.tenantId(), store.nextVersion(), ctx.userAccountId());
        try {
            for (ParamOverride o : lines) {
                store.insertLine(ctx.tenantId(), id, o);
            }
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("override-overlap", "Two lines of the same key and scope overlap in"
                    + " time, or a line breaks a rule of its parameter: " + rootMessage(e));
        }
        return get(id);
    }

    /** DRAFT → PENDING_APPROVAL with a Core workflow; a flow that approves at once activates the set. */
    @SaasTransactional
    public SetView submit(UUID id) {
        OverrideSet s = store.find(id, true).orElseThrow(() -> ApiException.notFound("override set", id));
        if (!OverrideSet.DRAFT.equals(s.status())) {
            throw ApiException.conflict("invalid-status", "Only a DRAFT override set can be submitted (it is "
                    + s.status() + ")");
        }
        List<ParamOverride> lines = store.lines(id);
        requireWithinBounds(lines);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("overrideVersion", s.version());
        summary.put("lineCount", lines.size());
        summary.put("keys", lines.stream().map(ParamOverride::key).distinct().collect(Collectors.joining(", ")));
        store.updateStatus(id, OverrideSet.PENDING_APPROVAL, null);
        StartResult res = workflow.start(new StartRequest(SaasProcessTypes.LEGAL_PARAM_OVERRIDE, SUBJECT_TYPE, id,
                null, "legal-override:" + id + ":"
                        + (s.workflowInstanceId() == null ? "first" : "after-" + s.workflowInstanceId()), null, null, null, null, null, null, summary,
                Map.of(), Map.of()));
        // the outcome may already have been applied (a flow without steps completes inside start)
        OverrideSet now = store.find(id, true).orElseThrow();
        store.updateStatus(id, now.status(), res.instanceId());
        if ("APPROVED".equals(res.status()) && OverrideSet.PENDING_APPROVAL.equals(now.status())) {
            applyOutcome(id, "APPROVED");
        }
        return get(id);
    }

    /**
     * The workflow outcome: APPROVED → ACTIVE (the previous ACTIVE set → SUPERSEDED), REJECTED → REJECTED, WITHDRAWN /
     * CANCELLED → DRAFT. An approved set that the current pack no longer allows (a FLOOR / CAP line now out of
     * bounds) is refused: the callback fails and the set stays pending.
     */
    @SaasTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome) {
        OverrideSet s = store.find(id, true).orElseThrow(() -> ApiException.notFound("override set", id));
        if (!OverrideSet.PENDING_APPROVAL.equals(s.status())) {
            return Map.of("overrideSetId", id.toString(), "status", s.status(), "applied", false);
        }
        switch (outcome) {
            case "APPROVED" -> {
                List<ParamOverride> lines = store.lines(id);
                LegalPack pack = requireWithinBounds(lines);
                Optional<OverrideSet> prev = store.activeSet();
                List<ParamOverride> before = prev.map(p -> store.lines(p.id())).orElse(List.of());
                prev.ifPresent(p -> store.updateStatus(p.id(), OverrideSet.SUPERSEDED, null));
                store.activate(id, pack == null ? null : pack.id());
                UUID tenant = TenantContext.current().tenantId();
                resolver.evictActiveSet(tenant);
                Changes changes = changes(before, lines);
                outbox.publish(new LegalParameterOverridesActivated(tenant, id, s.version(),
                        prev.map(OverrideSet::id).orElse(null), changes.keys(), changes.effectiveDate(),
                        changes.tenantWide(), changes.legalEntityIds()));
            }
            case "REJECTED" -> store.updateStatus(id, OverrideSet.REJECTED, null);
            default -> store.updateStatus(id, OverrideSet.DRAFT, null);
        }
        OverrideSet after = store.find(id, false).orElseThrow();
        return Map.of("overrideSetId", id.toString(), "status", after.status(), "applied", true);
    }

    /**
     * @param tenantWide     a TENANT-level line changed: every legal entity of the tenant is affected
     * @param legalEntityIds legal entities with a changed LEGAL_ENTITY / LOCATION line, sorted
     */
    record Changes(List<String> keys, LocalDate effectiveDate, boolean tenantWide, List<UUID> legalEntityIds) {
    }

    /**
     * Keys whose lines differ between the previous ACTIVE set and the new one, and the earliest {@code valid_from}
     * among the differing lines (old and new). Lines are compared on scope, period and value, not on id or
     * justification: a re-entered identical line is no change for the consumers.
     */
    static Changes changes(List<ParamOverride> before, List<ParamOverride> after) {
        Map<String, Set<List<Object>>> old = byKey(before);
        Map<String, Set<List<Object>>> now = byKey(after);
        TreeSet<String> keys = new TreeSet<>();
        TreeSet<UUID> legalEntities = new TreeSet<>();
        boolean tenantWide = false;
        LocalDate earliest = null;
        for (String key : union(old.keySet(), now.keySet())) {
            Set<List<Object>> a = old.getOrDefault(key, Set.of());
            Set<List<Object>> b = now.getOrDefault(key, Set.of());
            if (a.equals(b)) {
                continue;
            }
            keys.add(key);
            for (List<Object> line : union(a, b)) {
                if (a.contains(line) && b.contains(line)) {
                    continue;
                }
                LocalDate from = (LocalDate) line.get(2);
                earliest = earliest == null || from.isBefore(earliest) ? from : earliest;
                if (line.get(0) instanceof UUID le) {
                    legalEntities.add(le);
                } else {
                    tenantWide = true;
                }
            }
        }
        return new Changes(List.copyOf(keys), earliest, tenantWide, List.copyOf(legalEntities));
    }

    private static Map<String, Set<List<Object>>> byKey(List<ParamOverride> lines) {
        Map<String, Set<List<Object>>> m = new HashMap<>();
        for (ParamOverride o : lines) {
            m.computeIfAbsent(o.key(), k -> new HashSet<>()).add(Arrays.asList(o.legalEntityId(), o.locationId(),
                    o.validFrom(), o.validTo(), comparable(o.value())));
        }
        return m;
    }

    /** BigDecimal equality ignores scale here, so 0.10 and 0.1 are the same value. */
    private static Object comparable(Object v) {
        return v instanceof BigDecimal d ? d.stripTrailingZeros() : v;
    }

    private static <T> Set<T> union(Set<T> a, Set<T> b) {
        Set<T> u = new HashSet<>(a);
        u.addAll(b);
        return u;
    }

    // ---------------------------------------------------------------- checks

    private ParamOverride line(LineRequest l) {
        if (l == null || l.key() == null || l.key().isBlank()) {
            throw ApiException.unprocessable("key-required", "The parameter key is required");
        }
        String key = l.key().strip();
        ParamDefinition def = resolver.definition(key).orElseThrow(() -> ApiException.unprocessable(
                "unknown-parameter", "Legal parameter " + key + " is not defined"));
        if (def.overrideRule() == OverrideRule.NONE) {
            throw ApiException.unprocessable("override-not-allowed", "The law does not allow overriding " + key);
        }
        if (l.locationId() != null && l.legalEntityId() == null) {
            throw ApiException.unprocessable("legal-entity-required",
                    "A location override needs the legal entity the location belongs to");
        }
        OverrideLevel level = OverrideLevel.of(l.legalEntityId(), l.locationId());
        if (!def.overrideScope().allows(level)) {
            throw ApiException.unprocessable("override-scope-not-allowed", key + " may be overridden down to "
                    + def.overrideScope() + " only, not at " + level);
        }
        if (l.validFrom() == null) {
            throw ApiException.unprocessable("valid-from-required", "The first day the override applies is required");
        }
        if (l.validTo() != null && !l.validTo().isAfter(l.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        if (l.justification() == null || l.justification().isBlank()) {
            throw ApiException.unprocessable("justification-required",
                    "Say why the company departs from the statutory value (e.g. the collective agreement)");
        }
        return new ParamOverride(null, null, key, l.legalEntityId(), l.locationId(), l.validFrom(), l.validTo(),
                value(def, l.value()), l.justification().strip(), l.evidenceDocId());
    }

    /** The entered value in the form the key's type needs. */
    static Object value(ParamDefinition def, Object v) {
        if (v == null) {
            throw ApiException.unprocessable("value-required", "The override value of " + def.key() + " is required");
        }
        if (!"SCALAR".equals(def.valueType())) {
            if (v instanceof Map<?, ?> || v instanceof List<?>) {
                return v;
            }
            throw ApiException.unprocessable("invalid-value", def.key() + " is a " + def.valueType()
                    + ": the value must be a JSON object or array");
        }
        return switch (def.scalarType()) {
            case "NUMBER", "MONEY", "RATE", "INT" -> {
                BigDecimal d;
                try {
                    d = v instanceof Number n ? new BigDecimal(n.toString()) : new BigDecimal(v.toString().strip());
                } catch (NumberFormatException e) {
                    throw ApiException.unprocessable("invalid-value", def.key() + " needs a number");
                }
                if ("INT".equals(def.scalarType()) && d.stripTrailingZeros().scale() > 0) {
                    throw ApiException.unprocessable("invalid-value", def.key() + " needs a whole number");
                }
                yield d;
            }
            case "BOOL" -> {
                if (v instanceof Boolean b) {
                    yield b;
                }
                throw ApiException.unprocessable("invalid-value", def.key() + " needs true or false");
            }
            case "DATE" -> {
                try {
                    yield LocalDate.parse(v.toString()).toString();
                } catch (DateTimeParseException e) {
                    throw ApiException.unprocessable("invalid-value", def.key() + " needs a date (yyyy-MM-dd)");
                }
            }
            default -> v.toString();
        };
    }

    /**
     * Refuses FLOOR / CAP lines outside the statutory values of the current pack they overlap; a FLOOR / CAP key
     * without any statutory value in the override period cannot be checked and is refused too (fail closed).
     *
     * @return the pack the lines were checked against, {@code null} when no pack is published yet and no line needs it
     */
    private LegalPack requireWithinBounds(List<ParamOverride> lines) {
        LegalPack pack = resolver.currentPack().orElse(null);
        List<Map<String, Object>> violations = new ArrayList<>();
        for (ParamOverride o : lines) {
            ParamDefinition def = resolver.definition(o.key()).orElse(null);
            if (def == null || (def.overrideRule() != OverrideRule.FLOOR && def.overrideRule() != OverrideRule.CAP)) {
                continue;
            }
            List<DatedValue> statutory = pack == null ? List.of() : resolver.history(pack, o.key()).stream()
                    .filter(v -> v.overlaps(o.validFrom(), o.validTo())).toList();
            if (statutory.isEmpty()) {
                violations.add(Map.of("key", o.key(), "reason", "NO_STATUTORY_VALUE"));
                continue;
            }
            for (Violation v : OverrideBounds.check(def, o, statutory)) {
                violations.add(Map.of("key", v.key(), "reason", v.rule() == OverrideRule.FLOOR ? "BELOW_FLOOR"
                        : "ABOVE_CAP", "statutoryFrom", v.statutoryFrom().toString(), "statutory", v.statutory(),
                        "override", v.override()));
            }
        }
        if (!violations.isEmpty()) {
            throw ApiException.unprocessable("override-out-of-bounds", "The law does not allow these override values",
                    Map.of("violations", violations));
        }
        return pack;
    }

    private static SetView view(OverrideSet s, List<ParamOverride> lines, boolean withLines) {
        return new SetView(s.id(), s.version(), s.status(), s.checkedAgainstPackId(), s.workflowInstanceId(),
                s.activatedAt(), s.createdAt(), s.createdBy(), lines.size(), withLines ? lines.stream()
                        .map(o -> new LineView(o.id(), o.key(), o.level().name(), o.legalEntityId(), o.locationId(),
                                o.validFrom(), o.validTo(), o.value(), o.justification(), o.evidenceDocId()))
                        .toList() : null);
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return m == null ? e.getClass().getSimpleName() : m.lines().findFirst().orElse(m);
    }
}
