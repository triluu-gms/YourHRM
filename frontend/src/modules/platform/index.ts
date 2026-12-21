import { platformForbiddenRoute, platformLoginRoute, platformRoute } from './shell';
import { registerPlatformMenu } from './menu';
import { consoleMenu, consoleRoutes } from './areas/console';
import { contentMenu, contentRoutes } from './areas/content';
import { billingMenu, billingRoutes } from './areas/billing';
import { governanceMenu, governanceRoutes } from './areas/governance';

/** The operator console (`/platform/**`): mounted at the root next to the tenant admin shell (`app/router.tsx`). */
export const platformMenu = [...consoleMenu, ...billingMenu, ...contentMenu, ...governanceMenu];
registerPlatformMenu(platformMenu);

export const platformRouteTree = platformRoute.addChildren([
  platformLoginRoute,
  platformForbiddenRoute,
  ...consoleRoutes,
  ...contentRoutes,
  ...billingRoutes,
  ...governanceRoutes,
]);
