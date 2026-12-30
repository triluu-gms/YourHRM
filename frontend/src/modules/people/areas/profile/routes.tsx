import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ExpiringCertificatesPage } from './CertificatesTab';
import { ChangeRequestsPage, MyChangeRequestsPage } from './ChangeRequestsPages';
import { MissingEmergencyContactsPage } from './EmergencyContactsTab';

/** Phase-2 profile pages (BR-PPL-018/019/022). Paths are linked from `menu.ts`; keep both in step. */
export const changeRequestsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/change-requests',
  beforeLoad: requirePermission(P.PERSON_UPDATE),
  component: ChangeRequestsPage,
});
export const expiringCertificatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/certificates/expiring',
  beforeLoad: requirePermission(P.EMPLOYEE_VIEW),
  component: ExpiringCertificatesPage,
});
export const missingEmergencyContactsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/emergency-contacts/missing',
  beforeLoad: requirePermission(P.EMPLOYEE_VIEW),
  component: MissingEmergencyContactsPage,
});
export const myChangeRequestsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/change-requests',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyChangeRequestsPage,
});

export const profileRoutes = [changeRequestsRoute, expiringCertificatesRoute, missingEmergencyContactsRoute, myChangeRequestsRoute];
