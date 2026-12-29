package vn.yourhrm.saas.internal.application.formlayout;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.formlayout.FormLayoutStore;
import vn.yourhrm.saas.internal.infra.formlayout.FormLayoutStore.FormSummary;
import vn.yourhrm.saas.internal.infra.formlayout.FormLayoutStore.Version;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * No-code customisation of standard forms (BR-SAAS-028): a tenant admin orders, hides and relabels (vi/en) the fields
 * and sections of a form a module declares, saves a draft, publishes it, and reverts to any older version (a new
 * version copied from it, so the history is never rewritten). An empty layout is the module's default form.
 * <p>The layout is presentation only and holds no data values: the owning module's API keeps validating every
 * request, so hiding a field the module requires cannot bypass it (the editor refuses to hide a field the form
 * definition locks). The form definitions live with the modules' screens; the server checks the layout's shape.
 * Every publish / revert is in the tenant's audit trail ({@code FORM_LAYOUT_PUBLISHED}).
 */
@Service
public class FormLayoutService {

    static final Pattern FORM_KEY = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$");
    static final Pattern ITEM_KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9_.]{0,63}$");
    static final int MAX_FIELDS = 200;
    static final int MAX_SECTIONS = 30;
    static final int MAX_LABEL = 100;

    /** @param layout {@code {"sections":[{key,labelVi,labelEn,hidden}], "fields":[{key,section,labelVi,labelEn,hidden}]}} */
    public record DraftRequest(JsonNode layout, String note) {
    }

    public record RevertRequest(String note) {
    }

    public record LayoutView(String formKey, int version, String status, JsonNode layout, String note,
            Integer revertedFrom, Instant createdAt, UUID createdBy, Instant publishedAt, UUID publishedBy) {
    }

    /** The layout a form applies: null version = the module's default. */
    public record Effective(String formKey, Integer version, JsonNode layout) {
    }

    public record FormView(String formKey, LayoutView published, LayoutView draft, List<LayoutView> versions) {
    }

    private final FormLayoutStore store;
    private final JsonMapper json;
    private final ObjectProvider<TenantAuditTrail> audit;

    public FormLayoutService(FormLayoutStore store, JsonMapper json, ObjectProvider<TenantAuditTrail> audit) {
        this.store = store;
        this.json = json;
        this.audit = audit;
    }

    @SaasTransactional(readOnly = true)
    public Effective effective(String formKey) {
        key(formKey);
        return store.published(tenant(), formKey)
                .map(v -> new Effective(formKey, v.version(), json.readTree(v.layout())))
                .orElseGet(() -> new Effective(formKey, null, json.createObjectNode()));
    }

    @SaasTransactional(readOnly = true)
    public List<FormSummary> forms() {
        return store.forms(tenant());
    }

    @SaasTransactional(readOnly = true)
    public FormView form(String formKey) {
        key(formKey);
        UUID t = tenant();
        return new FormView(formKey, store.published(t, formKey).map(this::view).orElse(null),
                store.draft(t, formKey).map(this::view).orElse(null),
                store.versions(t, formKey).stream().map(this::view).toList());
    }

    @SaasTransactional
    public FormView saveDraft(String formKey, DraftRequest r) {
        key(formKey);
        String layout = canonical(r == null ? null : r.layout());
        String note = note(r == null ? null : r.note());
        UUID t = tenant();
        store.lock(t, formKey);
        if (store.draft(t, formKey).isPresent()) {
            store.updateDraft(t, formKey, layout, note, user());
        } else {
            store.insertDraft(t, formKey, store.nextVersion(t, formKey), layout, note, user());
        }
        return form(formKey);
    }

    @SaasTransactional
    public FormView discardDraft(String formKey) {
        key(formKey);
        store.deleteDraft(tenant(), formKey);
        return form(formKey);
    }

    @SaasTransactional
    public FormView publish(String formKey) {
        key(formKey);
        UUID t = tenant();
        store.lock(t, formKey);
        Version draft = store.draft(t, formKey)
                .orElseThrow(() -> ApiException.conflict("form-layout-no-draft", "There is no draft to publish"));
        int number = Math.max(draft.version(), store.nextVersion(t, formKey) - 1);
        if (number != draft.version()) {
            number = store.nextVersion(t, formKey);
        }
        store.supersedePublished(t, formKey);
        store.publishDraft(t, formKey, number, user());
        audit(formKey, number, null);
        return form(formKey);
    }

    /** Publishes a copy of {@code version} as a new version; an open draft is kept. */
    @SaasTransactional
    public FormView revert(String formKey, int version, RevertRequest r) {
        key(formKey);
        UUID t = tenant();
        store.lock(t, formKey);
        Version old = store.version(t, formKey, version)
                .filter(v -> !"DRAFT".equals(v.status()))
                .orElseThrow(() -> ApiException.notFound("published form layout version", formKey + "#" + version));
        if ("PUBLISHED".equals(old.status())) {
            throw ApiException.conflict("form-layout-already-current", "This version is the one in use");
        }
        int next = nextAfterDraft(t, formKey);
        store.supersedePublished(t, formKey);
        store.insertPublished(t, formKey, next, old.layout(), note(r == null ? null : r.note()), version, user());
        audit(formKey, next, version);
        return form(formKey);
    }

    /** Back to the module's default form, as a new published version with an empty layout. */
    @SaasTransactional
    public FormView reset(String formKey) {
        key(formKey);
        UUID t = tenant();
        store.lock(t, formKey);
        if (store.published(t, formKey).map(v -> "{}".equals(v.layout().replace(" ", ""))).orElse(true)) {
            return form(formKey);
        }
        int next = nextAfterDraft(t, formKey);
        store.supersedePublished(t, formKey);
        store.insertPublished(t, formKey, next, "{}", "default", null, user());
        audit(formKey, next, 0);
        return form(formKey);
    }

    // ---------------------------------------------------------------------------------------------- validation

    /**
     * The layout in canonical form (known properties only, labels trimmed, empty ones dropped), refused when its
     * shape is wrong: unknown properties, bad or repeated keys, a field in an unknown section, labels too long or
     * with markup.
     */
    String canonical(JsonNode in) {
        if (in == null || in.isNull()) {
            return "{}";
        }
        if (!in.isObject()) {
            throw invalid("The layout is an object");
        }
        only(in, Set.of("sections", "fields"), "layout");
        ObjectNode out = json.createObjectNode();
        Set<String> sections = new HashSet<>();
        JsonNode ss = in.get("sections");
        if (ss != null && !ss.isNull()) {
            if (!ss.isArray() || ss.size() > MAX_SECTIONS) {
                throw invalid("sections is a list of at most " + MAX_SECTIONS);
            }
            ArrayNode arr = out.putArray("sections");
            for (JsonNode s : ss) {
                ObjectNode o = item(s, Set.of("key", "labelVi", "labelEn", "hidden"), "section");
                if (!sections.add(o.get("key").asString())) {
                    throw invalid("Section " + o.get("key").asString() + " appears twice");
                }
                arr.add(o);
            }
        }
        JsonNode fs = in.get("fields");
        if (fs != null && !fs.isNull()) {
            if (!fs.isArray() || fs.size() > MAX_FIELDS) {
                throw invalid("fields is a list of at most " + MAX_FIELDS);
            }
            Set<String> seen = new HashSet<>();
            ArrayNode arr = out.putArray("fields");
            for (JsonNode f : fs) {
                ObjectNode o = item(f, Set.of("key", "section", "labelVi", "labelEn", "hidden"), "field");
                if (!seen.add(o.get("key").asString())) {
                    throw invalid("Field " + o.get("key").asString() + " appears twice");
                }
                JsonNode sec = f.get("section");
                if (sec != null && !sec.isNull()) {
                    if (!sec.isString() || !sections.contains(sec.asString())) {
                        throw invalid("Field " + o.get("key").asString() + " is in an unknown section");
                    }
                    o.put("section", sec.asString());
                }
                arr.add(o);
            }
        }
        return json.writeValueAsString(out);
    }

    private ObjectNode item(JsonNode n, Set<String> allowed, String what) {
        if (n == null || !n.isObject()) {
            throw invalid("Each " + what + " is an object");
        }
        only(n, allowed, what);
        JsonNode k = n.get("key");
        if (k == null || !k.isString() || !ITEM_KEY.matcher(k.asString()).matches()) {
            throw invalid("A " + what + " needs a key of letters, digits, _ or .");
        }
        ObjectNode o = json.createObjectNode();
        o.put("key", k.asString());
        for (String label : List.of("labelVi", "labelEn")) {
            JsonNode l = n.get(label);
            if (l == null || l.isNull()) {
                continue;
            }
            if (!l.isString()) {
                throw invalid(label + " is text");
            }
            String v = l.asString().strip();
            if (v.length() > MAX_LABEL || v.matches("(?s).*[<>\\p{Cntrl}].*")) {
                throw invalid(label + " of " + k.asString() + " is at most " + MAX_LABEL
                        + " characters without < > or line breaks");
            }
            if (!v.isEmpty()) {
                o.put(label, v);
            }
        }
        JsonNode h = n.get("hidden");
        if (h != null && !h.isNull()) {
            if (!h.isBoolean()) {
                throw invalid("hidden is true or false");
            }
            if (h.asBoolean()) {
                o.put("hidden", true);
            }
        }
        return o;
    }

    private static void only(JsonNode n, Set<String> allowed, String what) {
        for (String name : n.propertyNames()) {
            if (!allowed.contains(name)) {
                throw invalid("Unknown property " + name + " in " + what);
            }
        }
    }

    private static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-form-layout", message);
    }

    private static void key(String formKey) {
        if (formKey == null || formKey.length() > 100 || !FORM_KEY.matcher(formKey).matches()) {
            throw ApiException.unprocessable("invalid-form-key", "A form key looks like people.family_member");
        }
    }

    private static String note(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String n = note.strip();
        if (n.length() > 500) {
            throw ApiException.unprocessable("invalid-form-layout", "The note is at most 500 characters");
        }
        return n;
    }

    /** A revert / reset takes the next number; an open draft keeps its number, so the new version goes after it. */
    private int nextAfterDraft(UUID t, String formKey) {
        return store.nextVersion(t, formKey);
    }

    private LayoutView view(Version v) {
        return new LayoutView(v.formKey(), v.version(), v.status(), json.readTree(v.layout()), v.note(),
                v.revertedFrom(), v.createdAt(), v.createdBy(), v.publishedAt(), v.publishedBy());
    }

    private void audit(String formKey, int version, Integer revertedFrom) {
        TenantAuditTrail trail = audit.getIfAvailable();
        if (trail != null) {
            Map<String, String> d = new LinkedHashMap<>();
            d.put("formKey", formKey);
            d.put("version", String.valueOf(version));
            Optional.ofNullable(revertedFrom).ifPresent(r -> d.put("revertedFrom", String.valueOf(r)));
            trail.append(tenant(), null, null, "FORM_LAYOUT_PUBLISHED", "form_layout", null, d);
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
