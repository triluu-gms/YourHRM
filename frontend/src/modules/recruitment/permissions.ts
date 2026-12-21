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
  PREBOARDING_VIEW: 'rec.preboarding.view',
  PREBOARDING_VERIFY: 'rec.preboarding.verify',
  PREBOARDING_VIEW_SENSITIVE: 'rec.preboarding.view_sensitive',
  PREBOARDING_CONFIG: 'rec.preboarding_config.update',
  HIRE_VIEW: 'rec.hire.view',
  HIRE_EXECUTE: 'rec.hire.execute',
  HIRE_OVERRIDE: 'rec.hire.override',
  HIRE_HANDOFF_PULL: 'rec.hire.handoff_pull',
  REFERRAL_PROGRAM_VIEW: 'rec.referral_program.view',
  REFERRAL_PROGRAM_UPDATE: 'rec.referral_program.update',
  REFERRAL_SUBMIT: 'rec.referral.submit',
  REFERRAL_VIEW: 'rec.referral.view',
  REFERRAL_UPDATE: 'rec.referral.update',
  COST_VIEW: 'rec.cost.view',
  COST_UPDATE: 'rec.cost.update',
  PRIVACY_VIEW: 'rec.privacy.view',
  PRIVACY_UPDATE: 'rec.privacy.update',
  LEGAL_HOLD_UPDATE: 'rec.legal_hold.update',
  CANDIDATE_DOCUMENT_VIEW: 'rec.candidate_document.view',
  CANDIDATE_DOCUMENT_VIEW_SENSITIVE: 'rec.candidate_document.view_sensitive',
  HIRING_REPORT_VIEW: 'rec.hiring_report.view',
} as const;
