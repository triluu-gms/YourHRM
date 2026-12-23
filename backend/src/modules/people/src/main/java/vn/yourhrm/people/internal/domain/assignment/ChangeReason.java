package vn.yourhrm.people.internal.domain.assignment;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A job-change reason (BR-PPL-032, US-PPL-035): what the change is, which approval (Core process type) it needs and
 * which legal document (decision and / or contract appendix) issues it.
 *
 * @param actionCode       stored in {@code hr.assignment.action_code} (TRANSFER, PROMOTION ...)
 * @param assignmentType   PRIMARY (a new version of the primary line), TEMP_TRANSFER (a separate, dated line),
 *                         CONCURRENT (kiêm nhiệm, a separate line in the same employment, BR-PPL-033) or SECONDMENT
 *                         (biệt phái to another legal entity, a separate dated line, BR-PPL-034)
 * @param processTypeCode  Core workflow process type; null = applied directly by HR without approval
 * @param decisionTypeCode decision type issued on approval (DecisionService.TYPES); null when no decision
 * @param documentKind     DECISION, DECISION_AND_APPENDIX (an appendix when contract terms change), APPENDIX or NONE
 * @param phase2           reasons only the system uses (REORG: the reorg mapping, BR-PPL-039): never requested by hand
 */
public record ChangeReason(String code, String nameVi, String nameEn, String actionCode, String assignmentType,
        String processTypeCode, String decisionTypeCode, String documentKind, boolean active, boolean phase2) {

    public static final String JOB_CHANGE = "hr.JOB_CHANGE";
    public static final String TEMPORARY_TRANSFER = "hr.TEMPORARY_TRANSFER";
    public static final Set<String> PROCESS_TYPES = Set.of(JOB_CHANGE, TEMPORARY_TRANSFER);
    public static final Set<String> DOCUMENT_KINDS = Set.of("DECISION", "DECISION_AND_APPENDIX", "APPENDIX", "NONE");
    public static final Set<String> ASSIGNMENT_TYPES = Set.of("PRIMARY", "TEMP_TRANSFER", "CONCURRENT", "SECONDMENT");

    public ChangeReason {
        Objects.requireNonNull(code, "code");
    }

    public boolean usable() {
        return active && !phase2;
    }

    public boolean needsDecision() {
        return documentKind.startsWith("DECISION");
    }

    public boolean temporaryTransfer() {
        return "TEMP_TRANSFER".equals(assignmentType);
    }

    /** Dev1 ppl-p2: a kiêm nhiệm line (BR-PPL-033). */
    public boolean concurrent() {
        return "CONCURRENT".equals(assignmentType);
    }

    /** Dev1 ppl-p2: a secondment line (BR-PPL-034). */
    public boolean secondment() {
        return "SECONDMENT".equals(assignmentType);
    }

    /** Vendor defaults (seed data of US-PPL-035); a tenant disables or adds reasons through a setting. */
    public static final List<ChangeReason> DEFAULTS = List.of(
            new ChangeReason("TRANSFER", "Điều chuyển", "Transfer", "TRANSFER", "PRIMARY", JOB_CHANGE, "TRANSFER",
                    "DECISION_AND_APPENDIX", true, false),
            new ChangeReason("PROMOTION", "Thăng chức", "Promotion", "PROMOTION", "PRIMARY", JOB_CHANGE, "PROMOTION",
                    "DECISION_AND_APPENDIX", true, false),
            new ChangeReason("DEMOTION", "Giáng chức", "Demotion", "DEMOTION", "PRIMARY", JOB_CHANGE, "DEMOTION",
                    "DECISION_AND_APPENDIX", true, false),
            new ChangeReason("TEMPORARY_TRANSFER", "Điều chuyển tạm thời (Điều 29)", "Temporary transfer (Art. 29)",
                    "TEMPORARY_TRANSFER", "TEMP_TRANSFER", TEMPORARY_TRANSFER, "TEMPORARY_TRANSFER", "DECISION", true,
                    false),
            new ChangeReason("JOB_TITLE_CHANGE", "Thay đổi chức danh", "Job title change", "JOB_CHANGE", "PRIMARY",
                    JOB_CHANGE, "JOB_CHANGE", "DECISION_AND_APPENDIX", true, false),
            new ChangeReason("MANAGER_CHANGE", "Thay đổi quản lý trực tiếp", "Line manager change", "MANAGER_CHANGE",
                    "PRIMARY", null, null, "NONE", true, false),
            new ChangeReason("LOCATION_CHANGE", "Thay đổi nơi làm việc", "Work location change", "LOCATION_CHANGE",
                    "PRIMARY", JOB_CHANGE, "TRANSFER", "DECISION_AND_APPENDIX", true, false),
            new ChangeReason("COST_CENTRE_CHANGE", "Thay đổi trung tâm chi phí", "Cost centre change",
                    "COST_CENTRE_CHANGE", "PRIMARY", null, null, "NONE", true, false),
            // Dev1 ppl-p2: secondment (BR-PPL-034) and concurrent position (BR-PPL-033) are separate lines
            new ChangeReason("SECONDMENT", "Biệt phái", "Secondment", "SECONDMENT", "SECONDMENT", JOB_CHANGE,
                    "SECONDMENT", "DECISION", true, false),
            new ChangeReason("CONCURRENT_POSITION", "Kiêm nhiệm", "Concurrent position", "CONCURRENT", "CONCURRENT",
                    JOB_CHANGE, "CONCURRENT_POSITION", "DECISION", true, false),
            // Dev1 ppl-p2: periodic grade step (BR-PPL-042), proposed from the due list as a mass change
            new ChangeReason("GRADE_STEP", "Nâng bậc định kỳ", "Periodic grade step", "GRADE_STEP", "PRIMARY",
                    JOB_CHANGE, "GRADE_STEP", "DECISION", true, false),
            new ChangeReason("REORG", "Tái cơ cấu", "Reorganisation", "REORG", "PRIMARY", null, "REORG", "DECISION", false,
                    true));

    /**
     * Applies one tenant override entry ({@code code} plus any of the record's fields) to this reason; Phase 2 reasons
     * stay inactive whatever the override says.
     */
    public ChangeReason with(Map<String, Object> o) {
        return new ChangeReason(code, str(o, "nameVi", nameVi), str(o, "nameEn", nameEn),
                str(o, "actionCode", actionCode), str(o, "assignmentType", assignmentType),
                o.containsKey("processTypeCode") ? (String) o.get("processTypeCode") : processTypeCode,
                o.containsKey("decisionTypeCode") ? (String) o.get("decisionTypeCode") : decisionTypeCode,
                str(o, "documentKind", documentKind),
                !phase2 && (o.containsKey("active") ? Boolean.TRUE.equals(o.get("active")) : active), phase2);
    }

    /** A tenant-defined reason (not in the defaults). */
    public static ChangeReason custom(Map<String, Object> o) {
        String code = (String) o.get("code");
        return new ChangeReason(code, str(o, "nameVi", code), str(o, "nameEn", code), str(o, "actionCode", code),
                str(o, "assignmentType", "PRIMARY"), (String) o.get("processTypeCode"),
                (String) o.get("decisionTypeCode"), str(o, "documentKind", "DECISION"),
                !o.containsKey("active") || Boolean.TRUE.equals(o.get("active")), false);
    }

    /** Problems of a tenant-defined configuration (an invalid reason is unusable). */
    public List<String> problems(Set<String> decisionTypes) {
        var out = new java.util.ArrayList<String>();
        if (!ASSIGNMENT_TYPES.contains(assignmentType)) {
            out.add("assignmentType must be one of " + ASSIGNMENT_TYPES);
        }
        if (processTypeCode != null && !PROCESS_TYPES.contains(processTypeCode)) {
            out.add("processTypeCode must be one of " + PROCESS_TYPES + " or null");
        }
        if (!DOCUMENT_KINDS.contains(documentKind)) {
            out.add("documentKind must be one of " + DOCUMENT_KINDS);
        }
        if (needsDecision() && (decisionTypeCode == null || !decisionTypes.contains(decisionTypeCode))) {
            out.add("decisionTypeCode must be a P1 decision type");
        }
        if (temporaryTransfer() && processTypeCode == null) {
            out.add("a temporary transfer needs an approval process");
        }
        if (secondment() && processTypeCode == null) {
            out.add("a secondment needs an approval process");
        }
        return out;
    }

    private static String str(Map<String, Object> o, String key, String fallback) {
        Object v = o.get(key);
        return v == null ? fallback : v.toString();
    }
}
