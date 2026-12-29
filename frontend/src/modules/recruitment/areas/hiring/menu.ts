import type { MenuEntry } from '@/shared/navigation';
import { RecruitmentPermissions as P } from '../../permissions';

/**
 * Menu entries of the recruitment area 'hiring' (Dev4); labels are `common:nav.rec.hiring.*` (added by `./i18n`),
 * paths are owned by `./routes.tsx`. The checklist page opens from an application (no menu entry).
 */
export const hiringMenu: MenuEntry[] = [
  {
    key: 'rec-hiring',
    labelKey: 'nav.rec.hiring.group',
    icon: 'solution',
    workspace: 'recruitment',
    children: [
      { key: 'rec-hire-handoffs', labelKey: 'nav.rec.hiring.handoffs', path: '/recruitment/hire-handoffs', permissions: [P.HIRE_VIEW] },
      { key: 'rec-referrals', labelKey: 'nav.rec.hiring.referrals', path: '/recruitment/referrals', permissions: [P.REFERRAL_VIEW, P.REFERRAL_PROGRAM_VIEW] },
      { key: 'rec-my-referrals', labelKey: 'nav.rec.hiring.myReferrals', path: '/recruitment/my-referrals', permissions: [P.REFERRAL_SUBMIT] },
      { key: 'rec-internal-board', labelKey: 'nav.rec.hiring.internalBoard', path: '/recruitment/internal-board', permissions: [P.INTERNAL_BOARD_SELF] },
      { key: 'rec-costs', labelKey: 'nav.rec.hiring.costs', path: '/recruitment/costs', permissions: [P.COST_VIEW] },
      { key: 'rec-hiring-reports', labelKey: 'nav.rec.hiring.reports', path: '/recruitment/hiring-reports', permissions: [P.HIRING_REPORT_VIEW] },
      { key: 'rec-candidate-privacy', labelKey: 'nav.rec.hiring.privacy', path: '/recruitment/candidate-privacy', permissions: [P.PRIVACY_VIEW] },
    ],
  },
];
