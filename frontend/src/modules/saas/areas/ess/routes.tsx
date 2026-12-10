import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute, rootRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { LEAVER_PERMISSIONS as LP } from './api';
import { AccountSecurityPage } from './AccountSecurityPage';
import { MyPrivacyPage } from './MyPrivacyPage';
import { LeaverHomePage } from './LeaverHomePage';
import { LeaverLoginPage } from './LeaverLoginPage';
import { ESS_PATHS } from './paths';
import './i18n';

/** Account and security: every signed-in user manages their own credentials and sessions (no permission). */
export const accountRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: ESS_PATHS.account,
  component: AccountSecurityPage,
});

export const myPrivacyRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: ESS_PATHS.privacy,
  beforeLoad: requirePermission(P.PRIVACY_SELF),
  component: MyPrivacyPage,
});

export const leaverHomeRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: ESS_PATHS.leaverHome,
  beforeLoad: requirePermission(LP.PAYSLIP_SELF, LP.PIT_SELF),
  component: LeaverHomePage,
});

/** Public: the former employee has no session yet. Hangs under the root, next to `/login`. */
export const leaverLoginRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: ESS_PATHS.leaverLogin,
  component: LeaverLoginPage,
});

export const essAdminRoutes: AnyRoute[] = [accountRoute, myPrivacyRoute, leaverHomeRoute];
export const essPublicRouteList: AnyRoute[] = [leaverLoginRoute];
