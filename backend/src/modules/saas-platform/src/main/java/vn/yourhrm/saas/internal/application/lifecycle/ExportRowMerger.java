package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Merges the clear values a {@code TenantExportContributor} supplied into the JSON lines of one page of rows
 * (D-dev2-02). Only the contributor's declared columns are written, under their own names; anything else it returned is
 * ignored, so a contributor cannot add or overwrite other fields.
 */
final class ExportRowMerger {

    private ExportRowMerger() {
    }

    static List<String> merge(JsonMapper json, List<String> lines, List<UUID> ids, Map<UUID, Map<String, Object>> values,
            Set<String> allowed) {
        if (values == null || values.isEmpty()) {
            return lines;
        }
        List<String> out = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            Map<String, Object> v = ids.get(i) == null ? null : values.get(ids.get(i));
            if (v == null || v.isEmpty()) {
                out.add(lines.get(i));
                continue;
            }
            ObjectNode row = (ObjectNode) json.readTree(lines.get(i));
            for (Map.Entry<String, Object> e : v.entrySet()) {
                if (allowed.contains(e.getKey())) {
                    row.set(e.getKey(), json.valueToTree(e.getValue()));
                }
            }
            out.add(json.writeValueAsString(row));
        }
        return out;
    }

    /** Adds one contributor's page result to the page's combined values. */
    static void add(Map<UUID, Map<String, Object>> into, Map<UUID, Map<String, Object>> page) {
        if (page != null) {
            page.forEach((id, cols) -> {
                if (id != null && cols != null) {
                    into.computeIfAbsent(id, k -> new HashMap<>()).putAll(cols);
                }
            });
        }
    }
}
