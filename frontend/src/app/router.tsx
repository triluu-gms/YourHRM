import { createRouter } from '@tanstack/react-router';
import type { QueryClient } from '@tanstack/react-query';
import { adminRoute, forbiddenRoute, loginRoute, rootRoute } from '@/shared/routing';
import { corePublicRoutes, coreRoutes } from '@/modules/core';
import { peoplePublicRoutes, peopleRoutes } from '@/modules/people';
import { attendanceRoutes } from '@/modules/time-attendance';
import { payrollRoutes } from '@/modules/payroll';
import { recruitmentPublicRoutes, recruitmentRoutes } from '@/modules/recruitment';
import { saasPublicRoutes, saasRoutes } from '@/modules/saas';
import { platformRouteTree } from '@/modules/platform';

/** Composes the route tree: every module's routes hang under the admin shell. */
export function buildRouteTree() {
  return rootRoute.addChildren([loginRoute, ...corePublicRoutes, ...saasPublicRoutes, ...peoplePublicRoutes, ...recruitmentPublicRoutes, platformRouteTree, adminRoute.addChildren([forbiddenRoute, ...coreRoutes, ...peopleRoutes, ...attendanceRoutes, ...payrollRoutes, ...recruitmentRoutes, ...saasRoutes])]);
}

export function createAppRouter(queryClient: QueryClient) {
  return createRouter({
    routeTree: buildRouteTree(),
    context: { queryClient },
    defaultPreload: 'intent',
    scrollRestoration: true,
    defaultPendingMinMs: 200,
  });
}

declare module '@tanstack/react-router' {
  interface Register {
    router: ReturnType<typeof createAppRouter>;
  }
}
