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
];
