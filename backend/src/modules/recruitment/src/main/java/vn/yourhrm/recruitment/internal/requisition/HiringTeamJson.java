package vn.yourhrm.recruitment.internal.requisition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The stored form of a hiring team ({@code requisition.hiring_team}, {@code job_opening.hiring_team}):
 * {@code [{"user_account_id": .., "role": ..}]} as the DDL documents it, which the "assigned openings" visibility of
 * the pipeline matches on. The REST views keep {@code userAccountId}; reading also accepts that spelling (rows written
 * before the stored form was fixed).
 */
public final class HiringTeamJson {

    private HiringTeamJson() {
    }

    public static <T> String write(JsonMapper json, List<T> team, Function<T, UUID> user, Function<T, String> role) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (T m : team) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("user_account_id", user.apply(m) == null ? null : user.apply(m).toString());
            row.put("role", role.apply(m));
            out.add(row);
        }
        return json.writeValueAsString(out);
    }

    public static <T> List<T> read(JsonMapper json, String text, BiFunction<UUID, String, T> member) {
        List<T> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (JsonNode n : json.readTree(text)) {
            JsonNode id = n.hasNonNull("user_account_id") ? n.get("user_account_id") : n.get("userAccountId");
            out.add(member.apply(id == null || id.isNull() ? null : UUID.fromString(id.asString()),
                    n.hasNonNull("role") ? n.get("role").asString() : null));
        }
        return out;
    }
}
