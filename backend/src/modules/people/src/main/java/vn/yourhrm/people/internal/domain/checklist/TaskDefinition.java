package vn.yourhrm.people.internal.domain.checklist;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One task of a checklist template (BR-PPL-060): stored in {@code hr.checklist_template.task_definitions} as a JSON
 * object with the same field names.
 *
 * @param ownerRole          {@link #HR}, {@link #MANAGER} (the employee's line manager), {@link #EMPLOYEE} (the
 *                           employee in ESS) or a Core role code (e.g. {@code IT}, {@code FINANCE}, {@code ADMIN}):
 *                           every holder of that role whose data scope covers the employee
 * @param dueOffsetDays      calendar days from the checklist's anchor date (hire date, last working date, transfer
 *                           date); negative = before it
 * @param category           {@link #CATEGORIES}; CLEARANCE tasks are the department sign-offs of an offboarding
 *                           (BR-PPL-062)
 */
public record TaskDefinition(String title, String description, String ownerRole, int dueOffsetDays, boolean mandatory,
        boolean requiresAttachment, String category) {

    public static final String HR = "HR";
    public static final String MANAGER = "MANAGER";
    public static final String EMPLOYEE = "EMPLOYEE";
    public static final Set<String> CATEGORIES = Set.of("GENERAL", "CLEARANCE", "ASSET", "DOCUMENT", "ACCESS",
            "TRAINING");
    public static final int MAX_TASKS = 100;
    public static final int MAX_OFFSET = 365;

    private static final Pattern ROLE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");

    /** A finding of {@link #parse}: the index of the task and the problem. */
    public record Problem(int index, String field, String message) {
    }

    /** Parsed tasks, or the problems that stop the template from being saved. */
    public record Parsed(List<TaskDefinition> tasks, List<Problem> problems) {
        public boolean valid() {
            return problems.isEmpty();
        }
    }

    public boolean clearance() {
        return "CLEARANCE".equals(category);
    }

    /** The JSON object stored in the template. */
    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        if (description != null) {
            m.put("description", description);
        }
        m.put("ownerRole", ownerRole);
        m.put("dueOffsetDays", dueOffsetDays);
        m.put("mandatory", mandatory);
        m.put("requiresAttachment", requiresAttachment);
        m.put("category", category);
        return m;
    }

    /**
     * Validates and normalises the task list of a template: 1..{@value #MAX_TASKS} tasks, a title (≤ 200), a valid
     * owner role, an offset within ±{@value #MAX_OFFSET} days and a known category (default GENERAL).
     */
    public static Parsed parse(List<Map<String, Object>> raw) {
        List<TaskDefinition> tasks = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            problems.add(new Problem(-1, "tasks", "A template needs at least one task"));
            return new Parsed(List.of(), problems);
        }
        if (raw.size() > MAX_TASKS) {
            problems.add(new Problem(-1, "tasks", "A template has at most " + MAX_TASKS + " tasks"));
        }
        for (int i = 0; i < raw.size(); i++) {
            Map<String, Object> t = raw.get(i) == null ? Map.of() : raw.get(i);
            String title = text(t.get("title"));
            if (title == null || title.length() > 200) {
                problems.add(new Problem(i, "title", "The title is required (at most 200 characters)"));
            }
            String description = text(t.get("description"));
            if (description != null && description.length() > 2000) {
                problems.add(new Problem(i, "description", "The description has at most 2000 characters"));
            }
            String owner = text(t.get("ownerRole"));
            owner = owner == null ? HR : owner.toUpperCase(Locale.ROOT);
            if (!ROLE.matcher(owner).matches()) {
                problems.add(new Problem(i, "ownerRole", "The owner is HR, MANAGER, EMPLOYEE or a role code"));
            }
            Integer offset = integer(t.get("dueOffsetDays"));
            if (offset == null) {
                offset = 0;
            }
            if (Math.abs(offset) > MAX_OFFSET) {
                problems.add(new Problem(i, "dueOffsetDays", "The due offset lies within ±" + MAX_OFFSET + " days"));
            }
            String category = text(t.get("category"));
            category = category == null ? "GENERAL" : category.toUpperCase(Locale.ROOT);
            if (!CATEGORIES.contains(category)) {
                problems.add(new Problem(i, "category", "The category is one of " + CATEGORIES));
            }
            tasks.add(new TaskDefinition(title, description, owner, offset, bool(t.get("mandatory"), true),
                    bool(t.get("requiresAttachment"), false), category));
        }
        return new Parsed(problems.isEmpty() ? List.copyOf(tasks) : List.of(), problems);
    }

    private static String text(Object v) {
        if (v == null) {
            return null;
        }
        String s = v.toString().strip();
        return s.isEmpty() ? null : s;
    }

    private static Integer integer(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? null : Integer.valueOf(v.toString().strip());
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE; // reported as out of range
        }
    }

    private static boolean bool(Object v, boolean dflt) {
        return v == null ? dflt : v instanceof Boolean b ? b : Boolean.parseBoolean(v.toString());
    }
}
