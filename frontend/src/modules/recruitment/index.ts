import type { AnyRoute } from '@tanstack/react-router';
import type { ShellRegistry } from '@/shared/navigation';
import { recruitmentMenu } from './menu';
import { planningRoutes } from './areas/planning/routes';
import { candidatesRoutes } from './areas/candidates/routes';
import { selectionRoutes } from './areas/selection/routes';
import { hiringRoutes } from './areas/hiring/routes';

/** What the Recruitment module (BRD 05, phase 2) plugs into the app: menu + routes under the admin shell. */
export const recruitmentRegistry: Partial<ShellRegistry> = {
  menu: recruitmentMenu,
};

export const recruitmentRoutes: AnyRoute[] = [...planningRoutes, ...candidatesRoutes, ...selectionRoutes, ...hiringRoutes];
