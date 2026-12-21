/**
 * Recruitment permission codes (backend `vn.yourhrm.recruitment.api.RecruitmentPermissions`); menus, guards and gates
 * use these only. One section per work slice: add codes only inside your own section (keeps the four dev branches
 * mergeable).
 */
export const RecruitmentPermissions = {
  // --- Dev1: staffing plans, requisitions, openings, postings, career site ---
  // --- Dev2: candidates, applications, pipeline, screening, communications ---
  // --- Dev3: interviews, scorecards, assessments, offers ---
  // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports ---
} as const;
