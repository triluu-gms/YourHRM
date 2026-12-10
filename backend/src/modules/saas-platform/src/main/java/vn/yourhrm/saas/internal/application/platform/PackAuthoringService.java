package vn.yourhrm.saas.internal.application.platform;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.LegalParameterPackPublished;
import vn.yourhrm.saas.internal.application.legal.LegalParameterResolver;
import vn.yourhrm.saas.internal.domain.legal.DatedValue;
import vn.yourhrm.saas.internal.domain.legal.LegalPack;
import vn.yourhrm.saas.internal.domain.legal.MultiContractRule;
import vn.yourhrm.saas.internal.domain.legal.OverrideBounds;
import vn.yourhrm.saas.internal.domain.legal.OverrideLevel;
import vn.yourhrm.saas.internal.domain.legal.OverrideRule;
import vn.yourhrm.saas.internal.domain.legal.PackContentDiff;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore.ActiveLine;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore.PackRow;
import vn.yourhrm.saas.internal.infra.legal.PackAuthoringStore.ValueRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Legal change, operator side (process P10, US-SAAS-030/031/032, ADR-0010/0025): an author drafts a new pack (by
 * default a copy of the current one, packs being cumulative), edits its values while it is DRAFT, sends it to the
 * golden test run (IN_TEST, with the suite run reference), an approver other than the author signs it off (APPROVED,
 * the consultant sign-off), and a publisher publishes it: it becomes the current pack, the previous one SUPERSEDED,
 * its content hash is stored, and {@code saas.LegalParameterPackPublished} lists the changed keys. Publication also
 * checks every tenant's ACTIVE FLOOR / CAP overrides of the changed keys against the new statute and reports the
 * ones it now breaks (the resolver already lets the statute win; the tenants must be told and re-approve).
 *
 * <p>Callers bind the operator ({@code PlatformContext.callAsOperator}); the database guards immutability.
 */
@Service
public class PackAuthoringService {

    public record CreatePack(String title, List<Map<String, Object>> legalReferences, Boolean copyFromCurrent) {
    }

    public record NewValue(String key, LocalDate validFrom, LocalDate validTo, Object value,
            Map<String, Object> rows, String legalRef, String note) {
    }

    public record NewDefinition(String key, String domainCode, String valueType, String scalarType, String unit,
            String overrideRule, String overrideScope, String descriptionVi, String descriptionEn) {
    }

    public record PackView(UUID id, String packCode, long version, String title, String status,
            Object legalReferences, UUID supersedesPackId, String testSuiteRef, UUID createdBy, UUID approvedBy,
            Instant publishedAt, String contentSha256, List<ValueRow> values) {
    }

    public record OverrideConflict(UUID tenantId, UUID overrideSetId, int overrideVersion, String key,
            UUID legalEntityId, UUID locationId, LocalDate validFrom, OverrideBounds.Violation violation) {
    }

    public record PublishResult(PackView pack, List<String> changedKeys, LocalDate effectiveDate,
            List<OverrideConflict> overrideConflicts) {
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PackAuthoringStore store;
    private final PlatformOutbox outbox;
    private final LegalParameterResolver resolver;

    public PackAuthoringService(PackAuthoringStore store, PlatformOutbox outbox, LegalParameterResolver resolver) {
        this.store = store;
        this.outbox = outbox;
        this.resolver = resolver;
    }

    // ---------------------------------------------------------------- reading

    @PlatformTransactional(readOnly = true)
    public List<PackView> list() {
        return store.packs(LegalPack.VN).stream().map(p -> view(p, null)).toList();
    }

    @PlatformTransactional(readOnly = true)
    public PackView get(UUID id) {
        PackRow p = store.pack(id, false).orElseThrow(() -> ApiException.notFound("legal pack", id));
        return view(p, store.values(id));
    }

    @PlatformTransactional(readOnly = true)
    public List<ParamDefinition> definitions() {
        return List.copyOf(store.definitions().values());
    }

    // ---------------------------------------------------------------- authoring

    /** A new key of the catalogue (US-SAAS-030). Keys are never redefined: a different meaning is a new key. */
    @PlatformTransactional
    public ParamDefinition define(NewDefinition d) {
        if (d == null || blank(d.key()) || blank(d.domainCode()) || blank(d.valueType()) || blank(d.descriptionVi())
                || blank(d.descriptionEn())) {
            throw ApiException.unprocessable("invalid-definition",
                    "key, domainCode, valueType, descriptionVi and descriptionEn are required");
        }
        OverrideRule rule;
        OverrideLevel scope;
        try {
            rule = d.overrideRule() == null ? OverrideRule.NONE : OverrideRule.valueOf(d.overrideRule());
            scope = d.overrideScope() == null ? null : OverrideLevel.valueOf(d.overrideScope());
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-definition", "Unknown override rule or scope");
        }
        ParamDefinition def = new ParamDefinition(d.key().strip(), d.domainCode().strip(), d.valueType().strip(),
                blank(d.scalarType()) ? null : d.scalarType().strip(), blank(d.unit()) ? null : d.unit().strip(),
                rule, scope, d.descriptionVi().strip(), d.descriptionEn().strip());
        try {
            if (!store.insertDefinition(def)) {
                throw ApiException.conflict("definition-exists", "Legal parameter " + def.key()
                        + " is already defined; a different meaning needs a new key");
            }
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("invalid-definition", rootMessage(e));
        }
        return def;
    }

    @PlatformTransactional
    public PackView create(CreatePack req) {
        if (req == null || blank(req.title())) {
            throw ApiException.unprocessable("title-required", "A pack needs a title (e.g. the decree it implements)");
        }
        List<Map<String, Object>> refs = req.legalReferences() == null ? List.of() : req.legalReferences();
        if (refs.isEmpty()) {
            throw ApiException.unprocessable("legal-references-required",
                    "Name the legal documents the pack implements (legalReferences)");
        }
        PackRow current = store.packs(LegalPack.VN).stream().filter(p -> "PUBLISHED".equals(p.status()))
                .findFirst().orElse(null);
        UUID id = store.insertPack(LegalPack.VN, store.nextVersion(LegalPack.VN), req.title().strip(),
                JSON.writeValueAsString(refs), current == null ? null : current.id(), operator());
        if (current != null && !Boolean.FALSE.equals(req.copyFromCurrent())) {
            store.copyContent(current.id(), id);
        }
        return get(id);
    }

    @PlatformTransactional
    public PackView addValue(UUID packId, NewValue v) {
        requireStatus(packId, "DRAFT");
        if (v == null || blank(v.key())) {
            throw ApiException.unprocessable("key-required", "The parameter key is required");
        }
        ParamDefinition def = store.definitions().get(v.key().strip());
        if (def == null) {
            throw ApiException.unprocessable("unknown-parameter", "Legal parameter " + v.key()
                    + " is not defined; define the key first");
        }
        if (v.validFrom() == null) {
            throw ApiException.unprocessable("valid-from-required", "The first day the value applies is required");
        }
        if (v.validTo() != null && !v.validTo().isAfter(v.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        if (blank(v.legalRef())) {
            throw ApiException.unprocessable("legal-ref-required", "Cite the article / clause the value comes from");
        }
        Map<String, Object> rows = v.rows() == null ? Map.of() : v.rows();
        Object value = value(def, v.value(), rows);
        try {
            store.insertValue(packId, def.key(), v.validFrom(), v.validTo(), value, v.legalRef().strip(),
                    blank(v.note()) ? null : v.note().strip(), rows);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("value-overlap", "The value overlaps another value of " + def.key()
                    + " in this pack: " + rootMessage(e));
        }
        return get(packId);
    }

    @PlatformTransactional
    public PackView deleteValue(UUID packId, UUID valueId) {
        requireStatus(packId, "DRAFT");
        if (!store.valuePack(valueId).map(packId::equals).orElse(false)) {
            throw ApiException.notFound("value of the pack", valueId);
        }
        store.deleteValue(valueId);
        return get(packId);
    }

    // ---------------------------------------------------------------- lifecycle

    @PlatformTransactional
    public PackView submitForTest(UUID packId, String testSuiteRef) {
        requireStatus(packId, "DRAFT");
        if (blank(testSuiteRef)) {
            throw ApiException.unprocessable("test-suite-required",
                    "Name the golden payroll suite run the pack goes through (NFR-PAY-008)");
        }
        if (store.values(packId).isEmpty()) {
            throw ApiException.unprocessable("empty-pack", "The pack has no values");
        }
        store.toTest(packId, testSuiteRef.strip());
        return get(packId);
    }

    /** Back to DRAFT from IN_TEST (the golden run failed) or APPROVED (not yet published); the sign-off is void. */
    @PlatformTransactional
    public PackView returnToDraft(UUID packId) {
        PackRow p = lock(packId);
        if (!"IN_TEST".equals(p.status()) && !"APPROVED".equals(p.status())) {
            throw invalidStatus(p, "IN_TEST or APPROVED");
        }
        store.setStatus(packId, "DRAFT");
        return get(packId);
    }

    /** The consultant sign-off: never by the pack's author (four eyes). */
    @PlatformTransactional
    public PackView approve(UUID packId) {
        PackRow p = requireStatus(packId, "IN_TEST");
        UUID op = operator();
        if (op.equals(p.createdBy())) {
            throw ApiException.unprocessable("four-eyes", "The author of a pack cannot approve it");
        }
        store.approve(packId, op);
        return get(packId);
    }

    @PlatformTransactional
    public PublishResult publish(UUID packId) {
        PackRow p = requireStatus(packId, "APPROVED");
        PackRow previous = store.publishedForUpdate(p.packCode()).orElse(null);
        List<ValueRow> values = store.values(packId);
        List<ValueRow> before = previous == null ? List.of() : store.values(previous.id());
        if (previous != null) {
            store.setStatus(previous.id(), "SUPERSEDED");
        }
        store.publish(packId, sha256(values));
        PackContentDiff diff = PackContentDiff.of(entries(before), entries(values));
        outbox.publish(new LegalParameterPackPublished(packId, p.packCode(), p.version(),
                previous == null ? null : previous.id(), previous == null ? null : previous.version(),
                diff.changedKeys(), diff.effectiveDate()));
        List<OverrideConflict> conflicts = conflicts(diff.changedKeys(), values);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    resolver.evictPacks();
                }
            });
        }
        return new PublishResult(get(packId), diff.changedKeys(), diff.effectiveDate(), conflicts);
    }

    // ---------------------------------------------------------------- helpers

    /** ACTIVE FLOOR / CAP override lines of every tenant that the new statute of a changed key now breaks. */
    private List<OverrideConflict> conflicts(List<String> changedKeys, List<ValueRow> values) {
        Map<String, ParamDefinition> defs = store.definitions();
        List<String> bounded = changedKeys.stream().filter(k -> defs.containsKey(k)
                && (defs.get(k).overrideRule() == OverrideRule.FLOOR || defs.get(k).overrideRule() == OverrideRule.CAP))
                .toList();
        List<OverrideConflict> out = new ArrayList<>();
        for (ActiveLine a : store.activeLines(bounded)) {
            List<DatedValue> statute = values.stream().filter(v -> v.key().equals(a.line().key()))
                    .map(v -> new DatedValue(v.id(), v.validFrom(), v.validTo(), v.value(), v.legalRef())).toList();
            for (OverrideBounds.Violation viol : OverrideBounds.check(defs.get(a.line().key()), a.line(), statute)) {
                out.add(new OverrideConflict(a.tenantId(), a.overrideSetId(), a.overrideVersion(), a.line().key(),
                        a.line().legalEntityId(), a.line().locationId(), a.line().validFrom(), viol));
            }
        }
        return out;
    }

    /** The value in the form its key's type needs; a MAP is either inline (an object) or held in {@code rows}. */
    static Object value(ParamDefinition def, Object v, Map<String, Object> rows) {
        if (def.isMap()) {
            if (!rows.isEmpty()) {
                if (v != null && !(v instanceof Map<?, ?> m && m.isEmpty())) {
                    throw ApiException.unprocessable("invalid-value", def.key()
                            + ": give the MAP either inline (value) or as rows, not both");
                }
                return Map.of();
            }
            if (v instanceof Map<?, ?>) {
                return v;
            }
            throw ApiException.unprocessable("invalid-value", def.key() + " is a MAP: give an object or rows");
        }
        if (!rows.isEmpty()) {
            throw ApiException.unprocessable("invalid-value", "Only a MAP key holds rows");
        }
        if (v == null) {
            throw ApiException.unprocessable("value-required", "The value of " + def.key() + " is required");
        }
        if (MultiContractRule.KEY.equals(def.key())) {
            MultiContractRule.problem(v).ifPresent(p -> {
                throw ApiException.unprocessable("invalid-value", def.key() + ": " + p);
            });
        }
        if (!"SCALAR".equals(def.valueType())) {
            if (v instanceof Map<?, ?> || v instanceof List<?>) {
                return v;
            }
            throw ApiException.unprocessable("invalid-value", def.key() + " is a " + def.valueType()
                    + ": give a JSON object or array");
        }
        try {
            return switch (def.scalarType()) {
                case "NUMBER", "MONEY", "RATE" -> v instanceof Number n ? new BigDecimal(n.toString())
                        : new BigDecimal(v.toString().strip());
                case "INT" -> new BigDecimal(v.toString().strip()).toBigIntegerExact();
                case "BOOL" -> {
                    if (v instanceof Boolean b) {
                        yield b;
                    }
                    String s = v.toString().strip();
                    if (!"true".equals(s) && !"false".equals(s)) {
                        throw new IllegalArgumentException(s);
                    }
                    yield Boolean.valueOf(s);
                }
                case "DATE" -> LocalDate.parse(v.toString().strip()).toString();
                default -> v.toString();
            };
        } catch (NumberFormatException | ArithmeticException | DateTimeParseException e) {
            throw ApiException.unprocessable("invalid-value", def.key() + " needs a " + def.scalarType()
                    + " value, not " + v);
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-value", def.key() + " needs true or false, not " + v);
        }
    }

    /** SHA-256 of the canonical content: every value (key, period, value, legal reference) and MAP row, sorted. */
    static String sha256(List<ValueRow> values) {
        List<String> lines = new ArrayList<>();
        for (ValueRow v : values) {
            lines.add(String.join("|", v.key(), String.valueOf(v.validFrom()), String.valueOf(v.validTo()),
                    canonical(v.value()), v.legalRef()));
            v.rows().forEach((k, r) -> lines.add(String.join("|", v.key(), String.valueOf(v.validFrom()), "row", k,
                    canonical(r))));
        }
        lines.sort(null);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String l : lines) {
                md.update(l.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String canonical(Object v) {
        return v instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : JSON.writeValueAsString(v);
    }

    private static List<PackContentDiff.Entry> entries(List<ValueRow> values) {
        return values.stream().map(v -> new PackContentDiff.Entry(v.key(), v.validFrom(), v.validTo(), v.value(),
                v.rows())).toList();
    }

    private PackRow lock(UUID packId) {
        return store.pack(packId, true).orElseThrow(() -> ApiException.notFound("legal pack", packId));
    }

    private PackRow requireStatus(UUID packId, String status) {
        PackRow p = lock(packId);
        if (!status.equals(p.status())) {
            throw invalidStatus(p, status);
        }
        return p;
    }

    private static ApiException invalidStatus(PackRow p, String expected) {
        return ApiException.conflict("invalid-status", "Pack " + p.version() + " is " + p.status()
                + "; this step needs it " + expected);
    }

    private PackView view(PackRow p, List<ValueRow> values) {
        Object refs = p.legalReferences() == null ? List.of() : JSON.readValue(p.legalReferences(), Object.class);
        return new PackView(p.id(), p.packCode(), p.version(), p.title(), p.status(), refs, p.supersedesPackId(),
                p.testSuiteRef(), p.createdBy(), p.approvedBy(), p.publishedAt(), p.contentSha256(), values);
    }

    private static UUID operator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("Pack authoring runs for a signed-in operator only");
        }
        return op;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }
}
