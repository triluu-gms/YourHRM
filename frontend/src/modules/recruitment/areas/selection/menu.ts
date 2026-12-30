import type { MenuEntry } from '@/shared/navigation';
import { RecruitmentPermissions as P } from '../../permissions';
import './i18n';

/**
 * Menu entries of the recruitment area 'selection' (Dev3); labels are `common:nav.rec.selection.*` (added by
 * `./i18n`). The application's interviews / offers page is opened from the application (Dev2), not the menu.
 */
export const selectionMenu: MenuEntry[] = [
  {
    key: 'rec-my-interviews',
    labelKey: 'nav.rec.selection.myInterviews',
    icon: 'calendar',
    workspace: 'me',
    path: '/recruitment/my-interviews',
    permissions: [P.SCORECARD_SUBMIT],
  },
  {
    key: 'rec-selection-reports',
    labelKey: 'nav.rec.selection.selectionReports',
    icon: 'chart',
    workspace: 'recruitment',
    path: '/recruitment/selection-reports',
    permissions: [P.SELECTION_REPORT_VIEW],
  },
];
