import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { ApiClientsPage } from './ApiClientsPage';
import './i18n';

/** Integration screens (Phase 2). Paths match `index.ts` (menu). */
export const apiClientsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/api-clients',
  beforeLoad: requirePermission(P.API_CLIENT_VIEW),
  component: ApiClientsPage,
});

export const integrationRouteList: AnyRoute[] = [apiClientsRoute];
