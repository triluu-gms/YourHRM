package vn.yourhrm.saas.internal.application.integration;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.PublicDataProvider;
import vn.yourhrm.saas.api.PublicDataProvider.Field;
import vn.yourhrm.saas.api.PublicDataProvider.FieldType;
import vn.yourhrm.saas.api.PublicDataProvider.Filter;
import vn.yourhrm.saas.api.PublicDataProvider.Query;
import vn.yourhrm.saas.api.PublicDataProvider.Resource;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.saas.internal.domain.integration.ApiScopes;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The read side of the public REST API (BR-SAAS-055): the catalogue of the resources the modules publish through
 * {@link PublicDataProvider}, one page of a resource for the bound {@link ApiCaller} (scope check, entitlement check,
 * legal-entity restriction, filters, cursor pagination) and the masking contract: {@code PII} fields only with
 * {@code personal_data:read}, {@code PAY} fields only with {@code pay_data:read}, undeclared keys dropped. Also
 * renders the OpenAPI 3 document of the version.
 */
@Service("saasPublicApiService")
public class PublicApiService {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    /** Filters the framework handles itself; every provider supports {@code id} and {@code legalEntityId}. */
    static final Set<String> FRAMEWORK_PARAMS = Set.of("cursor", "limit");

    public record Page(List<Map<String, Object>> data, PageInfo page) {
    }

    public record PageInfo(int limit, boolean hasMore, String nextCursor) {
    }

    private final ObjectProvider<PublicDataProvider> providers;
    private final ObjectProvider<Entitlements> entitlements;
    private final BusinessClock clock;
    private volatile Map<String, Entry> catalogue;

    private record Entry(PublicDataProvider provider, Resource resource) {
    }

    public PublicApiService(ObjectProvider<PublicDataProvider> providers, ObjectProvider<Entitlements> entitlements,
            BusinessClock clock) {
        this.providers = providers;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    /** Every published resource, by name. */
    public List<Resource> resources() {
        return catalogue().values().stream().map(Entry::resource).toList();
    }

    private Map<String, Entry> catalogue() {
        Map<String, Entry> c = catalogue;
        if (c == null) {
            Map<String, Entry> m = new LinkedHashMap<>();
            providers.orderedStream().forEach(p -> p.resources().forEach(r -> {
                if (!ApiScopes.isKnown(r.scope())) {
                    throw new IllegalStateException("Public resource " + r.name() + " uses unknown scope " + r.scope());
                }
                if (m.put(r.name(), new Entry(p, r)) != null) {
                    throw new IllegalStateException("Public resource " + r.name() + " is published twice");
                }
            }));
            c = Map.copyOf(m);
            catalogue = c;
        }
        return c;
    }

    /** One page of {@code name} for the bound caller; {@code params} are the raw query parameters. */
    public Page list(String name, Map<String, String> params) {
        ApiCaller caller = ApiCaller.current();
        Entry e = entry(name, caller);
        Map<String, Object> filters = filters(e.resource(), params);
        int limit = limit(params.get("limit"));
        UUID after = cursor(params.get("cursor"));
        List<Map<String, Object>> rows = run(e, caller, filters, after, limit);
        boolean more = rows.size() > limit;
        List<Map<String, Object>> page = more ? rows.subList(0, limit) : rows;
        String next = more ? encodeCursor((UUID) page.get(page.size() - 1).get("id")) : null;
        return new Page(page, new PageInfo(limit, more, next));
    }

    /** One item by id, or 404. */
    public Map<String, Object> get(String name, UUID id, Map<String, String> params) {
        ApiCaller caller = ApiCaller.current();
        Entry e = entry(name, caller);
        Map<String, Object> filters = filters(e.resource(), params);
        filters.put("id", id);
        List<Map<String, Object>> rows = run(e, caller, filters, null, 1);
        if (rows.isEmpty()) {
            throw ApiException.notFound(name, id);
        }
        return rows.get(0);
    }

    private Entry entry(String name, ApiCaller caller) {
        Entry e = catalogue().get(name);
        if (e == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown-resource", "No public resource " + name);
        }
        if (!caller.has(e.resource().scope())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "insufficient-scope",
                    "The API client lacks the scope " + e.resource().scope(), Map.of("scope", e.resource().scope()));
        }
        String feature = e.resource().featureKey();
        Entitlements ent = entitlements.getIfAvailable();
        if (feature != null && ent != null && ent.access(feature, null) == Entitlements.Access.NONE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "feature-not-entitled",
                    "The tenant's subscription does not include " + feature, Map.of("feature", feature));
        }
        return e;
    }

    private List<Map<String, Object>> run(Entry e, ApiCaller caller, Map<String, Object> filters, UUID after,
            int limit) {
        LocalDate asOf = filters.get("asOf") instanceof LocalDate d ? d : clock.today();
        ScopePredicate scope = caller.legalEntityIds().isEmpty() ? ScopePredicate.tenant()
                : new ScopePredicate(false, caller.legalEntityIds(), Set.of(), Set.of(), Set.of());
        UUID le = (UUID) filters.get("legalEntityId");
        if (le != null && !scope.tenantWide() && !scope.legalEntityIds().contains(le)) {
            return List.of();
        }
        MaskLevel mask = maskLevel(caller);
        List<Map<String, Object>> rows = e.provider().list(new Query(e.resource().name(), filters, asOf, after, limit,
                scope, mask));
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(mask(e.resource(), row, mask));
        }
        return out;
    }

    static MaskLevel maskLevel(ApiCaller caller) {
        boolean pii = caller.has(ApiScopes.PERSONAL_DATA);
        boolean pay = caller.has(ApiScopes.PAY_DATA);
        if (pii) {
            return MaskLevel.NONE;      // NONE shows pay too; pay is blanked below when the client lacks pay_data:read
        }
        return pay ? MaskLevel.PII : MaskLevel.PII_AND_PAY;
    }

    /** Keeps the declared fields only; blanks PII / PAY values the client may not see. */
    Map<String, Object> mask(Resource r, Map<String, Object> row, MaskLevel level) {
        ApiCaller caller = ApiCaller.current();
        boolean showPii = caller.has(ApiScopes.PERSONAL_DATA);
        boolean showPay = caller.has(ApiScopes.PAY_DATA);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Field f : r.fields()) {
            Object v = row.get(f.name());
            if ((f.sensitivity() == Sensitivity.PII && !showPii) || (f.sensitivity() == Sensitivity.PAY && !showPay)) {
                v = null;
            }
            if (v instanceof java.math.BigDecimal d) {
                v = d.toPlainString();          // decimals travel as strings: no binary floating point in clients
            }
            out.put(f.name(), v);
        }
        return out;
    }

    private static Map<String, Object> filters(Resource r, Map<String, String> params) {
        Map<String, FieldType> known = new HashMap<>();
        r.filters().forEach(f -> known.put(f.name(), f.type()));
        known.put("id", FieldType.UUID);
        known.put("legalEntityId", FieldType.UUID);
        Map<String, Object> out = new HashMap<>();
        for (Map.Entry<String, String> p : params.entrySet()) {
            if (FRAMEWORK_PARAMS.contains(p.getKey())) {
                continue;
            }
            FieldType type = known.get(p.getKey());
            if (type == null) {
                throw ApiException.unprocessable("unknown-parameter", "Unknown query parameter " + p.getKey(),
                        Map.of("parameter", p.getKey()));
            }
            if (p.getValue() == null || p.getValue().isBlank()) {
                continue;
            }
            out.put(p.getKey(), convert(p.getKey(), type, p.getValue().strip()));
        }
        return out;
    }

    private static Object convert(String name, FieldType type, String v) {
        try {
            return switch (type) {
                case UUID -> UUID.fromString(v);
                case DATE -> LocalDate.parse(v);
                case INTEGER -> Long.parseLong(v);
                case BOOLEAN -> {
                    if (!v.equals("true") && !v.equals("false")) {
                        throw new IllegalArgumentException(v);
                    }
                    yield Boolean.parseBoolean(v);
                }
                case DATETIME -> java.time.Instant.parse(v);
                default -> v;
            };
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw ApiException.unprocessable("invalid-parameter", "Invalid value of " + name,
                    Map.of("parameter", name));
        }
    }

    private static int limit(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LIMIT;
        }
        try {
            int n = Integer.parseInt(raw.strip());
            if (n < 1 || n > MAX_LIMIT) {
                throw new NumberFormatException();
            }
            return n;
        } catch (NumberFormatException e) {
            throw ApiException.unprocessable("invalid-parameter", "limit is 1.." + MAX_LIMIT,
                    Map.of("parameter", "limit"));
        }
    }

    static String encodeCursor(UUID id) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(("v1:" + id).getBytes(StandardCharsets.UTF_8));
    }

    static UUID cursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            String s = new String(Base64.getUrlDecoder().decode(raw.strip()), StandardCharsets.UTF_8);
            if (!s.startsWith("v1:")) {
                throw new IllegalArgumentException(s);
            }
            return UUID.fromString(s.substring(3));
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-cursor", "The cursor is not valid", Map.of("parameter", "cursor"));
        }
    }

    // ---------------------------------------------------------------- OpenAPI 3

    /** The OpenAPI 3.0 document of {@code /api/public/v1}. */
    public Map<String, Object> openApi(String serverUrl) {
        Map<String, Object> paths = new LinkedHashMap<>();
        Map<String, Object> schemas = new LinkedHashMap<>();
        schemas.put("Problem", Map.of("type", "object", "description", "RFC 9457 problem details", "properties",
                Map.of("type", Map.of("type", "string"), "title", Map.of("type", "string"), "status",
                        Map.of("type", "integer"), "detail", Map.of("type", "string"), "code",
                        Map.of("type", "string"))));
        schemas.put("PageInfo", Map.of("type", "object", "properties", Map.of("limit", Map.of("type", "integer"),
                "hasMore", Map.of("type", "boolean"), "nextCursor", Map.of("type", "string", "nullable", true))));
        Map<String, Object> errors = new LinkedHashMap<>();
        for (String code : List.of("401", "403", "404", "422", "429")) {
            errors.put(code, Map.of("description", switch (code) {
                case "401" -> "Missing or invalid credential";
                case "403" -> "Missing scope or feature not entitled";
                case "404" -> "Not found";
                case "422" -> "Invalid parameter";
                default -> "Rate limit reached; see Retry-After";
            }, "content", Map.of("application/problem+json",
                    Map.of("schema", Map.of("$ref", "#/components/schemas/Problem")))));
        }
        for (Resource r : resources()) {
            String schema = schemaName(r.name());
            Map<String, Object> props = new LinkedHashMap<>();
            for (Field f : r.fields()) {
                Map<String, Object> p = new LinkedHashMap<>(type(f.type()));
                p.put("nullable", true);
                String note = f.sensitivity() == Sensitivity.PII ? " (needs personal_data:read)"
                        : f.sensitivity() == Sensitivity.PAY ? " (needs pay_data:read)" : "";
                p.put("description", (f.description() == null ? "" : f.description()) + note);
                props.put(f.name(), p);
            }
            schemas.put(schema, Map.of("type", "object", "properties", props));
            List<Object> params = new ArrayList<>();
            params.add(param("cursor", "Opaque cursor of the next page", Map.of("type", "string")));
            params.add(param("limit", "Page size, 1.." + MAX_LIMIT + " (default " + DEFAULT_LIMIT + ")",
                    Map.of("type", "integer")));
            params.add(param("legalEntityId", "Only rows of this legal entity", type(FieldType.UUID)));
            for (Filter f : r.filters()) {
                params.add(param(f.name(), f.description(), type(f.type())));
            }
            Map<String, Object> responses = new LinkedHashMap<>();
            responses.put("200", Map.of("description", "One page", "content", Map.of("application/json",
                    Map.of("schema", Map.of("type", "object", "properties", Map.of(
                            "data", Map.of("type", "array", "items", Map.of("$ref", "#/components/schemas/" + schema)),
                            "page", Map.of("$ref", "#/components/schemas/PageInfo")))))));
            responses.putAll(errors);
            paths.put("/" + r.name(), Map.of("get", Map.of("summary", r.summaryEn(), "description",
                    r.summaryVi() == null ? "" : r.summaryVi(), "tags", List.of(r.module()), "operationId",
                    "list_" + r.name().replace('-', '_'), "parameters", params, "responses", responses,
                    "security", List.of(Map.of("apiKey", List.of()), Map.of("oauth2", List.of(r.scope()))))));
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("200", Map.of("description", "The item", "content", Map.of("application/json",
                    Map.of("schema", Map.of("$ref", "#/components/schemas/" + schema)))));
            one.putAll(errors);
            paths.put("/" + r.name() + "/{id}", Map.of("get", Map.of("summary", r.summaryEn() + " (one item)",
                    "tags", List.of(r.module()), "operationId", "get_" + r.name().replace('-', '_'),
                    "parameters", List.of(Map.of("name", "id", "in", "path", "required", true, "schema",
                            type(FieldType.UUID))),
                    "responses", one,
                    "security", List.of(Map.of("apiKey", List.of()), Map.of("oauth2", List.of(r.scope()))))));
        }
        Map<String, Object> scopes = new LinkedHashMap<>();
        ApiScopes.all().forEach(s -> scopes.put(s.code(), s.labelEn()));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("openapi", "3.0.3");
        doc.put("info", Map.of("title", "YourHRM public API", "version", "v1", "description",
                "Read-only access to the tenant's HR data. Errors are RFC 9457 problem details; POST requests need an "
                        + "Idempotency-Key header; pages are cursor based; limits answer 429 with Retry-After. Not supported yet: "
                        + "candidates / applicants (resource and webhook " + String.join(", ", vn.yourhrm.saas.internal.domain.integration.WebhookEvents.NOT_YET_SUPPORTED) + ")."));
        doc.put("x-not-supported", Map.of("resources", List.of("candidates"), "webhookEvents",
                vn.yourhrm.saas.internal.domain.integration.WebhookEvents.NOT_YET_SUPPORTED));
        doc.put("servers", List.of(Map.of("url", serverUrl)));
        doc.put("paths", paths);
        doc.put("components", Map.of("schemas", schemas, "securitySchemes", Map.of(
                "apiKey", Map.of("type", "http", "scheme", "bearer", "description", "API key <clientId>.<secret>"),
                "oauth2", Map.of("type", "oauth2", "flows", Map.of("clientCredentials", Map.of(
                        "tokenUrl", "/api/public/oauth/token", "scopes", scopes))))));
        return doc;
    }

    private static Map<String, Object> param(String name, String description, Map<String, Object> schema) {
        return Map.of("name", name, "in", "query", "required", false, "description",
                description == null ? "" : description, "schema", schema);
    }

    private static Map<String, Object> type(FieldType t) {
        return switch (t) {
            case UUID -> Map.of("type", "string", "format", "uuid");
            case DATE -> Map.of("type", "string", "format", "date");
            case DATETIME -> Map.of("type", "string", "format", "date-time");
            case INTEGER -> Map.of("type", "integer", "format", "int64");
            case DECIMAL -> Map.of("type", "string", "format", "decimal");
            case BOOLEAN -> Map.of("type", "boolean");
            default -> Map.of("type", "string");
        };
    }

    private static String schemaName(String resource) {
        StringBuilder sb = new StringBuilder();
        for (String part : resource.split("-")) {
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }
}
