import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { GlMappingsPage } from './GlMappingsPage';
import { GlJournalsPage } from './GlJournalsPage';
import './i18n';

/** GL mappings and journals (US-PAY-101/102). Paths match `menu.ts`. */
export const glMappingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/gl-mappings',
  beforeLoad: requirePermission(P.GL_VIEW),
  component: GlMappingsPage,
});

export const glJournalsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/gl-journals',
  beforeLoad: requirePermission(P.GL_EXPORT),
  component: GlJournalsPage,
});

export const glRoutes: AnyRoute[] = [glMappingsRoute, glJournalsRoute];
