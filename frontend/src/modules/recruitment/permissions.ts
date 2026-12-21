/**
 * Recruitment permission codes (backend `vn.yourhrm.recruitment.api.RecruitmentPermissions`); menus, guards and gates
 * use these only. One section per work slice: add codes only inside your own section (keeps the four dev branches
 * mergeable).
 */
export const RecruitmentPermissions = {
  // --- Dev1: staffing plans, requisitions, openings, postings, career site ---
  PLAN_VIEW: 'rec.plan.view',
  PLAN_UPDATE: 'rec.plan.update',
  PLAN_COST_VIEW: 'rec.plan.cost_view',
  REQUISITION_VIEW: 'rec.requisition.view',
  REQUISITION_CREATE: 'rec.requisition.create',
  REQUISITION_UPDATE: 'rec.requisition.update',
  REQUISITION_COMPENSATION_VIEW: 'rec.requisition.compensation_view',
  OPENING_VIEW: 'rec.opening.view',
  OPENING_UPDATE: 'rec.opening.update',
  POSTING_PUBLISH: 'rec.posting.publish',
  INTERNAL_BOARD_SELF: 'rec.internal_board.self',
  CAREER_SITE_SERVE: 'rec.career_site.serve',
  PLANNING_REPORT_VIEW: 'rec.planning_report.view',
  // --- Dev2: candidates, applications, pipeline, screening, communications ---
  // --- Dev3: interviews, scorecards, assessments, offers ---
  // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports ---
} as const;
