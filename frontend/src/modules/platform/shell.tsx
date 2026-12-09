import { Outlet, createRoute, useLocation } from '@tanstack/react-router';
import { z } from 'zod';
import { rootRoute } from '@/shared/routing';
import { PlatformLayout } from './areas/console/shell/PlatformLayout';
import { PlatformLoginPage } from './areas/console/shell/PlatformLoginPage';
import { PlatformForbiddenPage } from './areas/console/shell/PlatformForbiddenPage';
import { PLATFORM_LOGIN_PATH, requirePlatformSession, type PlatformSession } from './areas/console/session';
import './i18n';

/**
 * Operator console shell (BR-SAAS-032, US-SAAS-013): `/platform/**`, separate from the tenant admin shell and
 * authenticated with an operator-realm session (`/bff/platform/*`, never the tenant one). Every console page hangs
 * under {@link platformRoute} (`getParentRoute: () => platformRoute`) and gets `context.operator`; the login page is
 * the only child that is not guarded.
 *
 * Areas guard routes with `requirePlatformRole(...)` and actions with `<PlatformRoleGate anyOf=…>` (the tenant
 * `requirePermission` / `PermissionGate` read the tenant `/me`, which an operator does not have), and call the
 * back-office with `platformHttp`, whose 401 returns to the console's login page.
 */
function PlatformShell() {
  const { pathname } = useLocation();
  return pathname === PLATFORM_LOGIN_PATH ? <Outlet /> : <PlatformLayout />;
}

export const platformRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/platform',
  beforeLoad: async ({ context, location }): Promise<{ operator?: PlatformSession }> => {
    if (location.pathname === PLATFORM_LOGIN_PATH) return {};
    return requirePlatformSession(context, location.href);
  },
  component: PlatformShell,
});

export const platformLoginRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/login',
  validateSearch: z.object({ redirect: z.string().optional(), reason: z.string().optional() }),
  component: PlatformLoginPage,
});

export const platformForbiddenRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/forbidden',
  validateSearch: z.object({ roles: z.string().optional() }),
  component: PlatformForbiddenPage,
});

export {
  hasPlatformRole,
  platformHttp,
  PlatformRoleGate,
  requirePlatformRole,
  usePlatformOperator,
  usePlatformRole,
  type PlatformSession,
} from './areas/console/session';
