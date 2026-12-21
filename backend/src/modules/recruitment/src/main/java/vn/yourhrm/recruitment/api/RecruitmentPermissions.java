package vn.yourhrm.recruitment.api;

/**
 * Permission codes owned by Recruitment (registered through {@code RecruitmentPermissionCatalogue}; owner module
 * {@code rec}, so every code starts with {@code rec.}). One section per work slice: add codes only inside your own
 * section, so the four phase-2 dev branches merge without conflicts.
 */
public final class RecruitmentPermissions {

    private RecruitmentPermissions() {
    }

    // --- Dev1: staffing plans, requisitions, openings, postings, career site (BR-REC-001..019) ---

    // --- Dev2: candidates, applications, pipeline, screening, communications (BR-REC-020..032) ---

    // --- Dev3: interviews, scorecards, assessments, offers (BR-REC-033..047) ---

    // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports (BR-REC-048..063) ---
}
