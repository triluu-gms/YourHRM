import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { UsersListPage } from './UsersListPage';
import { UserDetailPage } from './UserDetailPage';
import { RolesListPage } from './RolesListPage';
import { RoleDetailPage } from './RoleDetailPage';
import { PermissionsPage } from './PermissionsPage';
import { SupportSessionsPage } from './SupportSessionsPage';
import { UserProvisioningPage } from './UserProvisioningPage';
import { GrantRequestsPage } from './GrantRequestsPage';
import { SodRulesPage } from './SodRulesPage';

/** Users & access area (US-CORE-030..035, 042). Paths are linked from `menu.ts`; the backend stays authoritative. */
export const usersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/users',
  beforeLoad: requirePermission(P.USER_VIEW),
  component: UsersListPage,
});
export const userDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/users/$userId',
  beforeLoad: requirePermission(P.USER_VIEW),
  component: function UserDetailRoute() {
    return <UserDetailPage userId={userDetailRoute.useParams().userId} />;
  },
});
export const rolesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/roles',
  beforeLoad: requirePermission(P.ROLE_VIEW),
  component: RolesListPage,
});
export const roleDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/roles/$roleId',
  beforeLoad: requirePermission(P.ROLE_VIEW),
  component: function RoleDetailRoute() {
    return <RoleDetailPage roleId={roleDetailRoute.useParams().roleId} />;
  },
});
export const permissionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/permissions',
  beforeLoad: requirePermission(P.PERMISSION_VIEW),
  component: PermissionsPage,
});
export const supportSessionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/support-sessions',
  beforeLoad: requirePermission(P.SUPPORT_SESSION_VIEW),
  component: SupportSessionsPage,
});

export const userProvisioningRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/user-provisioning',
  beforeLoad: requirePermission(P.USER_VIEW),
  component: UserProvisioningPage,
});

// Dev3 core-p2: privileged grant requests (linked from the approval notifications) and SoD rules.
export const grantRequestsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/access/grant-requests',
  beforeLoad: requirePermission(P.ROLE_ASSIGNMENT_VIEW),
  component: GrantRequestsPage,
});
export const sodRulesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/sod-rules',
  beforeLoad: requirePermission(P.SOD_RULE_VIEW),
  component: SodRulesPage,
});

export const accessRoutes = [
  usersRoute,
  userProvisioningRoute,
  userDetailRoute,
  rolesRoute,
  roleDetailRoute,
  permissionsRoute,
  supportSessionsRoute,
  grantRequestsRoute,
  sodRulesRoute,
];
