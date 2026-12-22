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
  CANDIDATE_VIEW: 'rec.candidate.view',
  CANDIDATE_MANAGE: 'rec.candidate.manage',
  CANDIDATE_VIEW_SENSITIVE: 'rec.candidate.view_sensitive',
  CANDIDATE_MERGE: 'rec.candidate.merge',
  COMPENSATION_VIEW: 'rec.compensation.view',
  APPLICATION_VIEW: 'rec.application.view',
  APPLICATION_VIEW_ASSIGNED: 'rec.application.view_assigned',
  APPLICATION_MANAGE: 'rec.application.manage',
  PIPELINE_CONFIG_VIEW: 'rec.pipeline_config.view',
  PIPELINE_CONFIG_MANAGE: 'rec.pipeline_config.manage',
  CANDIDATE_MESSAGE_SEND: 'rec.candidate_message.send',
  TALENT_POOL_VIEW: 'rec.talent_pool.view',
  TALENT_POOL_MANAGE: 'rec.talent_pool.manage',
  PIPELINE_REPORT_VIEW: 'rec.pipeline_report.view',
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
