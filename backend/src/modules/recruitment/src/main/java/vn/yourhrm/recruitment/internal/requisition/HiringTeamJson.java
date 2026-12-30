package vn.yourhrm.recruitment.internal.requisition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The stored form of a hiring team ({@code requisition.hiring_team}, {@code job_opening.hiring_team}):
 * {@code [{"user_account_id": .., "role": ..}]} as the DDL documents it, which the "assigned openings" visibility of
 * the pipeline matches on. The REST views keep {@code userAccountId}; reading also accepts that spelling (rows written
 * before the stored form was fixed).
 *
 * <p>D-rec-int-07: {@code role} is one of the fixed catalogue {@link #ROLES}; a requisition or opening save with any
 * other role is refused (422 {@code invalid-team-role}). R-13 groups by the members with role {@link #RECRUITER}.
 * Reading stays lenient (rows saved before the catalogue keep their text).
 */
public final class HiringTeamJson {

    public static final String HIRING_MANAGER = "HIRING_MANAGER";
    public static final String RECRUITER = "RECRUITER";
    public static final String INTERVIEWER = "INTERVIEWER";
    public static final String COORDINATOR = "COORDINATOR";
    /** The hiring-team role catalogue (D-rec-int-07), in display order. */
    public static final List<String> ROLES = List.of(HIRING_MANAGER, RECRUITER, INTERVIEWER, COORDINATOR);

    private HiringTeamJson() {
    }

    /** The catalogue code of {@code role} (trimmed, upper case), or null when it is not in {@link #ROLES}. */
    public static String normalise(String role) {
        if (role == null) {
            return null;
        }
        String r = role.strip().toUpperCase(Locale.ROOT);
        return ROLES.contains(r) ? r : null;
    }

    /** Refuses a team whose member has no role or a role outside the catalogue (422 {@code invalid-team-role}). */
    public static <T> void validate(List<T> team, Function<T, String> role) {
        if (team == null) {
            return;
        }
        for (T m : team) {
            if (normalise(role.apply(m)) == null) {
                throw ApiException.unprocessable("invalid-team-role",
                        "A hiring team role is one of " + String.join(", ", ROLES),
                        Map.of("role", role.apply(m) == null ? "" : role.apply(m), "allowed", ROLES));
            }
        }
    }

    public static <T> String write(JsonMapper json, List<T> team, Function<T, UUID> user, Function<T, String> role) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (T m : team) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("user_account_id", user.apply(m) == null ? null : user.apply(m).toString());
            String r = role.apply(m);
            row.put("role", normalise(r) != null ? normalise(r) : r);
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
