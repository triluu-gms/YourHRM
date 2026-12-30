import type { MenuEntry } from '@/shared/navigation';
import { RecruitmentPermissions as P } from '../../permissions';
import './i18n';

/** Menu entries of the recruitment area 'planning' (Dev1); labels `common:nav.rec.*` come from `./i18n`. */
export const planningMenu: MenuEntry[] = [
  {
    key: 'rec-planning',
    labelKey: 'nav.rec.planningGroup',
    icon: 'solution',
    workspace: 'recruitment',
    children: [
      { key: 'rec-plans', labelKey: 'nav.rec.plans', path: '/recruitment/staffing-plans', permissions: [P.PLAN_VIEW] },
      { key: 'rec-requisitions', labelKey: 'nav.rec.requisitions', path: '/recruitment/requisitions', permissions: [P.REQUISITION_VIEW] },
      { key: 'rec-openings', labelKey: 'nav.rec.openings', path: '/recruitment/openings', permissions: [P.OPENING_VIEW] },
      { key: 'rec-planning-reports', labelKey: 'nav.rec.planningReports', path: '/recruitment/planning-reports', permissions: [P.PLANNING_REPORT_VIEW] },
    ],
  },
];
