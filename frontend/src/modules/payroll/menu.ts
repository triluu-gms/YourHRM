import type { MenuEntry } from '@/shared/navigation';
import { PayrollPermissions as P } from './permissions';

/**
 * Payroll's contribution to the admin menu. Labels are `common:nav.pay.*` (added by `./common/i18n`); paths are owned
 * by `areas/<area>/routes.tsx` — keep both in step.
 */
export const payrollMenu: MenuEntry[] = [
  {
    key: 'pay-config',
    labelKey: 'nav.pay.configGroup',
    icon: 'setting',
    workspace: 'payroll',
    children: [
      { key: 'pay-components', labelKey: 'nav.pay.components', path: '/payroll/components', permissions: [P.COMPONENT_VIEW] },
      { key: 'pay-formulas', labelKey: 'nav.pay.formulas', path: '/payroll/formulas', permissions: [P.FORMULA_VIEW] },
      { key: 'pay-lookup-tables', labelKey: 'nav.pay.lookupTables', path: '/payroll/lookup-tables', permissions: [P.FORMULA_VIEW] },
      { key: 'pay-legal-values', labelKey: 'nav.pay.legalValues', path: '/payroll/legal-values', permissions: [P.COMPONENT_VIEW] },
      // Dev1 pay-p2
      { key: 'pay-net-scope-rules', labelKey: 'nav.pay.netScopeRules', path: '/payroll/net-scope-rules', permissions: [P.COMPONENT_VIEW] },
      { key: 'pay-fx-policies', labelKey: 'nav.pay.fxPolicies', path: '/payroll/fx-policies', permissions: [P.FX_VIEW] },
      { key: 'pay-cost-estimate', labelKey: 'nav.pay.costEstimate', path: '/payroll/cost-estimate', permissions: [P.ESTIMATE_RUN] },
    ],
  },
  {
    key: 'pay-groups-menu',
    labelKey: 'nav.pay.groupsGroup',
    icon: 'calendar',
    workspace: 'payroll',
    children: [
      { key: 'pay-groups', labelKey: 'nav.pay.payGroups', path: '/payroll/pay-groups', permissions: [P.PAYGROUP_VIEW] },
      { key: 'pay-group-rules', labelKey: 'nav.pay.payGroupRules', path: '/payroll/pay-group-rules', permissions: [P.PAYGROUP_VIEW] },
      {
        key: 'pay-group-assignments',
        labelKey: 'nav.pay.payGroupAssignments',
        path: '/payroll/pay-group-assignments',
        permissions: [P.PAYGROUP_VIEW],
      },
    ],
  },
  {
    key: 'pay-compensation',
    labelKey: 'nav.pay.compensationGroup',
    icon: 'wallet',
    workspace: 'payroll',
    children: [
      { key: 'pay-salary-structures', labelKey: 'nav.pay.salaryStructures', path: '/payroll/salary-structures', permissions: [P.COMPENSATION_VIEW] },
      { key: 'pay-scales', labelKey: 'nav.pay.payScales', path: '/payroll/pay-scales', permissions: [P.COMPENSATION_VIEW] },
      { key: 'pay-grade-bands', labelKey: 'nav.pay.gradeBands', path: '/payroll/grade-bands', permissions: [P.COMPENSATION_VIEW] },
    ],
  },
  {
    key: 'pay-processing',
    labelKey: 'nav.pay.processingGroup',
    icon: 'thunderbolt',
    workspace: 'payroll',
    children: [
      { key: 'pay-inputs', labelKey: 'nav.pay.inputs', path: '/payroll/inputs', permissions: [P.INPUT_VIEW] },
      // Dev4 pay-p2 (BR-PAY-086 P2, BR-PAY-094)
      { key: 'pay-people-events', labelKey: 'nav.pay.peopleEvents', path: '/payroll/people-events', permissions: [P.PEOPLE_EVENT_VIEW] },
      { key: 'pay-runs', labelKey: 'nav.pay.runs', path: '/payroll/runs', permissions: [P.RUN_VIEW] },
      { key: 'pay-simulation', labelKey: 'nav.pay.simulation', path: '/payroll/simulation', permissions: [P.SIMULATION_RUN] },
      { key: 'pay-retro', labelKey: 'nav.pay.retro', path: '/payroll/retro', permissions: [P.RUN_VIEW] },
      { key: 'pay-final-settlements', labelKey: 'nav.pay.finalSettlements', path: '/payroll/final-settlements', permissions: [P.SETTLEMENT_VIEW] },
      // Dev2 pay-p2
      { key: 'pay-bonus-rules', labelKey: 'nav.pay.bonusRules', path: '/payroll/bonus-rules', permissions: [P.BONUS_RULE_VIEW] },
      { key: 'pay-close-rules', labelKey: 'nav.pay.closeRules', path: '/payroll/close-rules', permissions: [P.CLOSE_RULE_VIEW] },
      // end Dev2 pay-p2
    ],
  },
  {
    key: 'pay-operations',
    labelKey: 'nav.pay.operationsGroup',
    icon: 'audit',
    workspace: 'payroll',
    children: [
      {
        key: 'pay-job-reports',
        labelKey: 'nav.pay.jobReports',
        path: '/payroll/jobs',
        permissions: [P.JOB_VIEW],
      },
    ],
  },
  {
    key: 'pay-statutory',
    labelKey: 'nav.pay.statutoryGroup',
    icon: 'safety',
    workspace: 'payroll',
    children: [
      { key: 'pay-si-contributions', labelKey: 'nav.pay.siContributions', path: '/payroll/si-contributions', permissions: [P.SI_VIEW] },
      { key: 'pay-si-declarations', labelKey: 'nav.pay.siDeclarations', path: '/payroll/si-declarations', permissions: [P.SI_DECLARATION] },
      { key: 'pay-pit-reports', labelKey: 'nav.pay.pitReports', path: '/payroll/pit/reports', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-declarations', labelKey: 'nav.pay.pitDeclarations', path: '/payroll/pit/declarations', permissions: [P.PIT_DECLARATION] },
      { key: 'pay-pit-authorisations', labelKey: 'nav.pay.pitAuthorisations', path: '/payroll/pit/authorisations', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-finalisation', labelKey: 'nav.pay.pitFinalisation', path: '/payroll/pit/finalisation', permissions: [P.PIT_DECLARATION] },
      { key: 'pay-pit-commitments', labelKey: 'nav.pay.pitCommitments', path: '/payroll/pit/commitments', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-residency', labelKey: 'nav.pay.pitResidency', path: '/payroll/pit/residency', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-certificates', labelKey: 'nav.pay.pitCertificates', path: '/payroll/pit/certificates', permissions: [P.PIT_DECLARATION] },
      { key: 'pay-casual-income', labelKey: 'nav.pay.casualIncome', path: '/payroll/casual-income', permissions: [P.PIT_VIEW] },
      // Dev3 pay-p2: statutory SI / PIT
      { key: 'pay-si-retro', labelKey: 'nav.pay.siRetro', path: '/payroll/si-retro', permissions: [P.SI_RETRO] },
      { key: 'pay-si-debts', labelKey: 'nav.pay.siDebts', path: '/payroll/si-debts', permissions: [P.SI_DEBT_VIEW] },
      { key: 'pay-pit-prior-income', labelKey: 'nav.pay.pitPriorIncome', path: '/payroll/pit/prior-income', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-retro', labelKey: 'nav.pay.pitRetro', path: '/payroll/pit/retro', permissions: [P.PIT_VIEW] },
      { key: 'pay-pit-sign', labelKey: 'nav.pay.pitSign', path: '/payroll/pit/sign', permissions: [P.PIT_DECLARATION] },
    ],
  },
  {
    key: 'pay-outputs',
    labelKey: 'nav.pay.outputsGroup',
    icon: 'bank',
    workspace: 'payroll',
    children: [
      { key: 'pay-payslips', labelKey: 'nav.pay.payslips', path: '/payroll/payslips', permissions: [P.PAYSLIP_VIEW] },
      { key: 'pay-bank-files', labelKey: 'nav.pay.bankFiles', path: '/payroll/bank-files', permissions: [P.BANKFILE_GENERATE] },
      { key: 'pay-bank-file-templates', labelKey: 'nav.pay.bankFileTemplates', path: '/payroll/bank-file-templates', permissions: [P.BANKFILE_VIEW] },
      // Dev4 pay-p2 (BR-PAY-111)
      { key: 'pay-payment-methods', labelKey: 'nav.pay.paymentMethods', path: '/payroll/payment-methods', permissions: [P.PAYMENT_METHOD_VIEW] },
      { key: 'pay-gl-journals', labelKey: 'nav.pay.glJournals', path: '/payroll/gl-journals', permissions: [P.GL_EXPORT] },
      { key: 'pay-gl-mappings', labelKey: 'nav.pay.glMappings', path: '/payroll/gl-mappings', permissions: [P.GL_VIEW] },
      // Dev1 pay-p2
      { key: 'pay-cost-allocation', labelKey: 'nav.pay.costAllocation', path: '/payroll/cost-allocation', permissions: [P.COSTALLOC_VIEW] },
    ],
  },
  {
    key: 'pay-loans',
    labelKey: 'nav.pay.loansGroup',
    icon: 'wallet',
    workspace: 'payroll',
    children: [
      { key: 'pay-loans-list', labelKey: 'nav.pay.loans', path: '/payroll/loans', permissions: [P.LOAN_VIEW] },
      { key: 'pay-deduction-orders', labelKey: 'nav.pay.deductionOrders', path: '/payroll/deduction-orders', permissions: [P.DEDUCTION_VIEW] },
      // Dev4 pay-p2 (BR-PAY-090)
      { key: 'pay-advances', labelKey: 'nav.pay.advances', path: '/payroll/advances', permissions: [P.ADVANCE_VIEW] },
    ],
  },
  {
    key: 'pay-golive',
    labelKey: 'nav.pay.goLiveGroup',
    icon: 'check',
    workspace: 'payroll',
    children: [
      { key: 'pay-opening-balances', labelKey: 'nav.pay.openingBalances', path: '/payroll/opening-balances', permissions: [P.OPENING_LOAD] },
      // Dev1 pay-p2
      { key: 'pay-starter-template', labelKey: 'nav.pay.starterTemplate', path: '/payroll/starter-template', permissions: [P.TEMPLATE_APPLY] },
      { key: 'pay-golden-pack', labelKey: 'nav.pay.goldenPack', path: '/payroll/golden-pack', permissions: [P.GOLDEN_VERIFY] },
      { key: 'pay-retention', labelKey: 'nav.pay.retention', path: '/payroll/retention', permissions: [P.RETENTION_VIEW] },
    ],
  },
  {
    key: 'pay-ess',
    labelKey: 'nav.pay.essGroup',
    icon: 'wallet',
    workspace: 'me',
    children: [
      { key: 'pay-me-payslips', labelKey: 'nav.pay.myPayslips', path: '/payroll/me/payslips', permissions: [P.PAYSLIP_SELF] },
      { key: 'pay-me-tax', labelKey: 'nav.pay.myTax', path: '/payroll/me/tax', permissions: [P.PIT_SELF] },
      { key: 'pay-me-loans', labelKey: 'nav.pay.myLoans', path: '/payroll/me/loans', permissions: [P.LOAN_SELF] },
      // Dev4 pay-p2 (BR-PAY-090)
      { key: 'pay-me-advances', labelKey: 'nav.pay.myAdvances', path: '/payroll/me/advances', permissions: [P.ADVANCE_SELF] },
    ],
  },
];
