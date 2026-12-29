import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { FormLayoutsPage } from './FormLayoutsPage';
import './i18n';

/** Form customisation (BR-SAAS-028). Path matches `index.ts`. */
export const formLayoutsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/form-layouts',
  beforeLoad: requirePermission(P.FORM_LAYOUT_VIEW),
  component: FormLayoutsPage,
});

export const formLayoutsRouteList: AnyRoute[] = [formLayoutsRoute];
