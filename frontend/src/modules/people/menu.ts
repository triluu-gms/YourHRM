import type { MenuEntry } from '@/shared/navigation';
import { PeoplePermissions as P } from './permissions';

/**
 * People's contribution to the admin menu. Labels are `common:nav.people.*` (added by `./i18n`); paths are owned by
 * `areas/<area>/routes.tsx` — keep both in step.
 */
export const peopleMenu: MenuEntry[] = [
  {
    key: 'people',
    labelKey: 'nav.people.group',
    icon: 'team',
    workspace: 'people',
    children: [
      { key: 'people-employees', labelKey: 'nav.people.employees', path: '/people/employees', permissions: [P.EMPLOYEE_VIEW] },
      { key: 'people-hire', labelKey: 'nav.people.hire', path: '/people/hires/new', permissions: [P.EMPLOYMENT_CREATE] },
      // P2C Dev2: Recruitment hand-offs (BR-PPL-050..053)
      { key: 'people-hire-handoffs', labelKey: 'nav.people.hireHandoffs', path: '/people/hire-handoffs', permissions: [P.EMPLOYMENT_CREATE] },
      { key: 'people-salary-records', labelKey: 'nav.people.salaryRecords', path: '/people/salary-records', permissions: [P.COMPENSATION_VIEW] },
      { key: 'people-separations', labelKey: 'nav.people.separations', path: '/people/separations', permissions: [P.SEPARATION_VIEW] },
      // Dev3 ppl-p2
      { key: 'people-checklists', labelKey: 'nav.people.checklists', path: '/people/checklists', permissions: [P.CHECKLIST_VIEW] },
      // Dev2 p2c: BR-PPL-060 templates
      { key: 'people-checklist-templates', labelKey: 'nav.people.checklistTemplates', path: '/people/checklist-templates', permissions: [P.CHECKLIST_TEMPLATE_VIEW] },
      { key: 'people-post-separation', labelKey: 'nav.people.postSeparation', path: '/people/post-separation', permissions: [P.POST_SEPARATION_VIEW] }, // Dev2 p2c BR-PPL-076
      { key: 'people-preboarding', labelKey: 'nav.people.preboarding', path: '/people/preboarding', permissions: [P.PREBOARDING_VIEW] },
      { key: 'people-discipline', labelKey: 'nav.people.discipline', path: '/people/discipline', permissions: [P.DISCIPLINE_VIEW] },
      { key: 'people-rewards', labelKey: 'nav.people.rewards', path: '/people/rewards', permissions: [P.REWARD_VIEW] },
      { key: 'people-liabilities', labelKey: 'nav.people.liabilities', path: '/people/liabilities', permissions: [P.LIABILITY_VIEW] }, // Dev2 p2c
      { key: 'people-work-suspensions', labelKey: 'nav.people.workSuspensions', path: '/people/work-suspensions', permissions: [P.DISCIPLINE_VIEW] }, // Dev8 p2c
      // Dev1 ppl-p2
      { key: 'people-mass-changes', labelKey: 'nav.people.massChanges', path: '/people/mass-changes', permissions: [P.MASS_CHANGE_MANAGE] },
      { key: 'people-grade-progression', labelKey: 'nav.people.gradeProgression', path: '/people/grade-progression', permissions: [P.GRADE_PROGRESSION_VIEW] },
    ],
  },
  {
    key: 'people-contracts',
    labelKey: 'nav.people.contractsGroup',
    icon: 'solution',
    workspace: 'people',
    children: [
      { key: 'people-contracts-expiring', labelKey: 'nav.people.contractsExpiring', path: '/people/contracts/expiring', permissions: [P.CONTRACT_VIEW] },
      { key: 'people-probations-ending', labelKey: 'nav.people.probationsEnding', path: '/people/contracts/probations-ending', permissions: [P.CONTRACT_VIEW] },
      { key: 'people-decision-legal-bases', labelKey: 'nav.people.decisionLegalBases', path: '/people/decisions/legal-bases', permissions: [P.DECISION_VIEW] },
    ],
  },
  {
    key: 'people-compliance',
    labelKey: 'nav.people.complianceGroup',
    icon: 'idcard',
    workspace: 'people',
    children: [
      { key: 'people-expiring-documents', labelKey: 'nav.people.expiringDocuments', path: '/people/expiring-documents', permissions: [P.EMPLOYEE_VIEW] },
      { key: 'people-residency-proposals', labelKey: 'nav.people.residencyProposals', path: '/people/residency-proposals', permissions: [P.TAX_RESIDENCY_UPDATE] },
      // Dev2 ppl-p2
      { key: 'people-change-requests', labelKey: 'nav.people.changeRequests', path: '/people/change-requests', permissions: [P.PERSON_UPDATE] },
      { key: 'people-certificates-expiring', labelKey: 'nav.people.certificatesExpiring', path: '/people/certificates/expiring', permissions: [P.EMPLOYEE_VIEW] },
      { key: 'people-emergency-missing', labelKey: 'nav.people.emergencyContactsMissing', path: '/people/emergency-contacts/missing', permissions: [P.EMPLOYEE_VIEW] },
    ],
  },
  // Dev2 ppl-p2
  {
    key: 'people-documents',
    labelKey: 'nav.people.documentsGroup',
    icon: 'file',
    workspace: 'people',
    children: [
      { key: 'people-letters', labelKey: 'nav.people.letters', path: '/people/letters', permissions: [P.LETTER_VIEW] },
      { key: 'people-document-categories', labelKey: 'nav.people.documentCategories', path: '/people/document-categories', permissions: [P.EMPLOYEE_DOCUMENT_VIEW] },
      { key: 'people-document-templates', labelKey: 'nav.people.documentTemplates', path: '/people/document-templates', permissions: ['core.document_template.view'] },
      { key: 'people-retention', labelKey: 'nav.people.retention', path: '/people/retention', permissions: [P.RETENTION_EXECUTE] },
    ],
  },
  {
    key: 'people-reports',
    labelKey: 'nav.people.reportsGroup',
    icon: 'chart',
    workspace: 'people',
    children: [
      { key: 'people-statutory-reports', labelKey: 'nav.people.statutoryReports', path: '/people/statutory-reports', permissions: [P.STATUTORY_REPORT_VIEW] },
      { key: 'people-labour-book', labelKey: 'nav.people.labourBook', path: '/people/reports/labour-book', permissions: [P.STATUTORY_REPORT_VIEW] },
      { key: 'people-dependant-registrations', labelKey: 'nav.people.dependantRegistrations', path: '/people/reports/dependant-registrations', permissions: [P.STATUTORY_REPORT_VIEW] },
      { key: 'people-concurrent-employment', labelKey: 'nav.people.concurrentEmployment', path: '/people/reports/concurrent-employment', permissions: [P.EMPLOYEE_VIEW] },
      { key: 'people-opening-balance', labelKey: 'nav.people.openingBalance', path: '/people/opening-balance', permissions: [P.IMPORT_RUN] },
      { key: 'people-integration-inbox', labelKey: 'nav.people.integrationInbox', path: '/people/integration-inbox', permissions: [P.IMPORT_RUN] },
    ],
  },
  // Dev4 ppl-p2
  {
    key: 'people-talent',
    labelKey: 'nav.people.talentGroup',
    icon: 'audit',
    workspace: 'people',
    children: [
      { key: 'people-appraisal-cycles', labelKey: 'nav.people.appraisalCycles', path: '/people/appraisal-cycles', permissions: [P.APPRAISAL_VIEW] },
      { key: 'people-appraisal-templates', labelKey: 'nav.people.appraisalTemplates', path: '/people/appraisal-templates', permissions: [P.APPRAISAL_UPDATE] }, // Dev2 p2c
      { key: 'people-kpis', labelKey: 'nav.people.kpiLibrary', path: '/people/kpis', permissions: [P.APPRAISAL_VIEW, P.APPRAISAL_UPDATE, P.APPRAISAL_REVIEW, P.APPRAISAL_CALIBRATE] }, // PPL-P2C-05 any of the four
      { key: 'people-training-sessions', labelKey: 'nav.people.trainingSessions', path: '/people/training-sessions', permissions: [P.TRAINING_VIEW] },
      { key: 'people-training-courses', labelKey: 'nav.people.trainingCourses', path: '/people/training-courses', permissions: [P.TRAINING_VIEW] }, // Dev2 p2c
      { key: 'people-training-bonds', labelKey: 'nav.people.trainingBonds', path: '/people/training-bonds', permissions: [P.TRAINING_VIEW] }, // Dev2 p2c
      { key: 'people-training-compliance', labelKey: 'nav.people.trainingCompliance', path: '/people/training-compliance', permissions: [P.TRAINING_VIEW] },
      { key: 'people-expense-claims', labelKey: 'nav.people.expenseClaims', path: '/people/expense-claims', permissions: [P.EXPENSE_VIEW] },
      { key: 'people-expense-exports', labelKey: 'nav.people.expenseExports', path: '/people/expense-exports', permissions: [P.EXPENSE_EXPORT] },
      { key: 'people-expense-config', labelKey: 'nav.people.expenseConfig', path: '/people/expense-config', permissions: [P.EXPENSE_CONFIG] }, // Dev2 p2c
    ],
  },
  {
    key: 'people-ess',
    labelKey: 'nav.people.essGroup',
    icon: 'user',
    workspace: 'me',
    children: [
      { key: 'people-me', labelKey: 'nav.people.myProfile', path: '/people/me', permissions: [P.ESS_VIEW] },
      { key: 'people-me-family', labelKey: 'nav.people.myFamily', path: '/people/me/family', permissions: [P.ESS_VIEW] },
      { key: 'people-me-bank', labelKey: 'nav.people.myBankAccounts', path: '/people/me/bank-accounts', permissions: [P.ESS_VIEW] },
      { key: 'people-me-documents', labelKey: 'nav.people.myDocuments', path: '/people/me/documents', permissions: [P.CONTRACT_VIEW] },
      // Dev2 ppl-p2
      { key: 'people-me-change-requests', labelKey: 'nav.people.myChangeRequests', path: '/people/me/change-requests', permissions: [P.ESS_VIEW] },
      { key: 'people-me-letters', labelKey: 'nav.people.myLetters', path: '/people/me/letters', permissions: [P.ESS_VIEW] },
      { key: 'people-me-employee-documents', labelKey: 'nav.people.myEmployeeDocuments', path: '/people/me/employee-documents', permissions: [P.ESS_VIEW] },
      { key: 'people-me-resignation', labelKey: 'nav.people.myResignation', path: '/people/me/resignation', permissions: [P.ESS_VIEW] },
      { key: 'people-me-exit-interview', labelKey: 'nav.people.myExitInterview', path: '/people/me/exit-interview', permissions: [P.ESS_VIEW] }, // Dev2 p2c BR-PPL-062
      // Dev4 ppl-p2
      { key: 'people-me-appraisals', labelKey: 'nav.people.myAppraisals', path: '/people/me/appraisals', permissions: [P.ESS_VIEW] },
      { key: 'people-me-peer-reviews', labelKey: 'nav.people.myPeerReviews', path: '/people/me/peer-reviews', permissions: [P.ESS_VIEW] }, // Dev8 PPL-P2C-06
      { key: 'people-me-training', labelKey: 'nav.people.myTraining', path: '/people/me/training', permissions: [P.ESS_VIEW] },
      { key: 'people-me-expenses', labelKey: 'nav.people.myExpenses', path: '/people/me/expenses', permissions: [P.ESS_VIEW] },
      // Dev1 ppl-p2
      { key: 'people-mss-team', labelKey: 'nav.people.myTeam', path: '/people/mss/team', permissions: [P.MSS_TEAM_VIEW] },
      { key: 'people-mss-delegations', labelKey: 'nav.people.myDelegations', path: '/people/mss/delegations', permissions: [P.MSS_DELEGATION_MANAGE] },
      { key: 'people-mss-appraisals', labelKey: 'nav.people.teamAppraisals', path: '/people/mss/appraisals', permissions: [P.APPRAISAL_REVIEW] }, // Dev2 p2c
    ],
  },
];
