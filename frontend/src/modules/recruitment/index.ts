import type { AnyRoute } from '@tanstack/react-router';
import type { ShellRegistry } from '@/shared/navigation';
import { recruitmentMenu } from './menu';
import { planningRoutes } from './areas/planning/routes';
import { candidatesRoutes } from './areas/candidates/routes';
import { selectionRoutes } from './areas/selection/routes';
import { hiringRoutes } from './areas/hiring/routes';
import { recruitmentPublicRoutes as publicRoutes } from './areas/public/routes';

/** What the Recruitment module (BRD 05, phase 2) plugs into the app: menu + routes under the admin shell. */
export const recruitmentRegistry: Partial<ShellRegistry> = {
  menu: recruitmentMenu,
};

export const recruitmentRoutes: AnyRoute[] = [...planningRoutes, ...candidatesRoutes, ...selectionRoutes, ...hiringRoutes];

/** Public pages outside the admin shell (no session): career site and candidate portal (P2C). */
export const recruitmentPublicRoutes: AnyRoute[] = [...publicRoutes];
