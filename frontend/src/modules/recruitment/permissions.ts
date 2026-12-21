/**
 * Recruitment permission codes (backend `vn.yourhrm.recruitment.api.RecruitmentPermissions`); menus, guards and gates
 * use these only. One section per work slice: add codes only inside your own section (keeps the four dev branches
 * mergeable).
 */
export const RecruitmentPermissions = {
  // --- Dev1: staffing plans, requisitions, openings, postings, career site ---
  // --- Dev2: candidates, applications, pipeline, screening, communications ---
  // --- Dev3: interviews, scorecards, assessments, offers ---
  INTERVIEW_VIEW: 'rec.interview.view',
  INTERVIEW_MANAGE: 'rec.interview.manage',
  SCORECARD_SUBMIT: 'rec.scorecard.submit',
  SCORECARD_VIEW: 'rec.scorecard.view',
  ASSESSMENT_VIEW: 'rec.assessment.view',
  ASSESSMENT_MANAGE: 'rec.assessment.manage',
  OFFER_VIEW: 'rec.offer.view',
  OFFER_MANAGE: 'rec.offer.manage',
  OFFER_COMPENSATION_VIEW: 'rec.offer_compensation.view',
  OFFER_RESPOND: 'rec.offer.respond',
  SELECTION_REPORT_VIEW: 'rec.selection_report.view',
  // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports ---
} as const;
