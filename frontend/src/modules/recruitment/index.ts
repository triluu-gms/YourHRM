import type { AnyRoute } from '@tanstack/react-router';
import type { ShellRegistry } from '@/shared/navigation';
import { recruitmentMenu } from './menu';
import { planningRoutes } from './areas/planning/routes';
import { candidatesRoutes } from './areas/candidates/routes';
import { selectionRoutes } from './areas/selection/routes';
import { hiringRoutes } from './areas/hiring/routes';
import { recruitmentPublicRoutes as publicRoutes } from './areas/public/routes';
import { NS as CANDIDATES_NS } from './areas/candidates/i18n';

/** What the Recruitment module (BRD 05, phase 2) plugs into the app: menu + routes under the admin shell. */
export const recruitmentRegistry: Partial<ShellRegistry> = {
  menu: recruitmentMenu,
  // REC-P2C-07: switching on the cross-border CV parser needs the controller's legal basis, ticked by the admin
  settingEnableConfirmations: {
    'rec.cv_parser_cross_border_opt_in': {
      ns: CANDIDATES_NS,
      titleKey: 'cvCrossBorder.title',
      statementKeys: ['cvCrossBorder.processingContract', 'cvCrossBorder.transferAssessment', 'cvCrossBorder.candidateNotice'],
    },
  },
};

export const recruitmentRoutes: AnyRoute[] = [...planningRoutes, ...candidatesRoutes, ...selectionRoutes, ...hiringRoutes];

/** Public pages outside the admin shell (no session): career site and candidate portal (P2C). */
export const recruitmentPublicRoutes: AnyRoute[] = [...publicRoutes];
