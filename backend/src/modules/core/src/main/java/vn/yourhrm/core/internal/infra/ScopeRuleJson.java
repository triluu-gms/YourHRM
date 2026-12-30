package vn.yourhrm.core.internal.infra;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.internal.domain.authz.ScopeRule;

/**
 * {@code core.role_assignment.scope_rule} / {@code core.role_grant_request.scope_rule} jsonb (BR-CORE-032, P2C Dev1):
 * {@code {"employeeCategoryCodes":[...],"gradeStructureId":"..","gradeMinRank":1,"gradeMaxRank":3}}.
 */
public final class ScopeRuleJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ScopeRuleJson() {
    }

    public static ScopeRule read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        JsonNode n = JSON.readTree(json);
        Set<String> codes = new java.util.TreeSet<>();
        JsonNode c = n.get("employeeCategoryCodes");
        if (c != null && c.isArray()) {
            c.forEach(x -> codes.add(x.asString()));
        }
        JsonNode s = n.get("gradeStructureId");
        JsonNode min = n.get("gradeMinRank");
        JsonNode max = n.get("gradeMaxRank");
        return new ScopeRule(codes, s == null || s.isNull() ? null : UUID.fromString(s.asString()),
                min == null || min.isNull() ? null : min.asInt(), max == null || max.isNull() ? null : max.asInt());
    }

    public static String write(ScopeRule r) {
        if (r == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeCategoryCodes", List.copyOf(r.employeeCategoryCodes()));
        m.put("gradeStructureId", r.gradeStructureId() == null ? null : r.gradeStructureId().toString());
        m.put("gradeMinRank", r.gradeMinRank());
        m.put("gradeMaxRank", r.gradeMaxRank());
        return JSON.writeValueAsString(m);
    }
}
