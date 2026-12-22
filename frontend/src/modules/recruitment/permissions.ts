/**
 * Recruitment permission codes (backend `vn.yourhrm.recruitment.api.RecruitmentPermissions`); menus, guards and gates
 * use these only. One section per work slice: add codes only inside your own section (keeps the four dev branches
 * mergeable).
 */
export const RecruitmentPermissions = {
  // --- Dev1: staffing plans, requisitions, openings, postings, career site ---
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
  // --- Dev4: pre-boarding, hire hand-off, referrals, cost, privacy, reports ---
} as const;
