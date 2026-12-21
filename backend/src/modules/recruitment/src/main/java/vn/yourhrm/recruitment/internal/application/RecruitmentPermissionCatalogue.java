package vn.yourhrm.recruitment.internal.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.auth.api.PermissionDefinition;

/**
 * Recruitment's permission catalogue, registered by Core into {@code core.permission}. Each work slice fills only its
 * own method (keeps the four phase-2 dev branches mergeable).
 */
@Component
class RecruitmentPermissionCatalogue implements PermissionCatalogue {

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<PermissionDefinition> permissions() {
        List<PermissionDefinition> all = new ArrayList<>();
        all.addAll(planning());
        all.addAll(candidates());
        all.addAll(selection());
        all.addAll(hiring());
        return List.copyOf(all);
    }

    /** Dev1: staffing plans, requisitions, openings, postings, career site. */
    private static List<PermissionDefinition> planning() {
        return List.of();
    }

    /** Dev2: candidates, applications, pipeline, screening, communications. */
    private static List<PermissionDefinition> candidates() {
        return List.of();
    }

    /** Dev3: interviews, scorecards, assessments, offers. */
    private static List<PermissionDefinition> selection() {
        return List.of();
    }

    /** Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports. */
    private static List<PermissionDefinition> hiring() {
        return List.of();
    }
}
