import { createRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { ImportsPage } from './ImportsPage';
import { ImportJobPage } from './ImportJobPage';
import './i18n';

const importsSearch = z.object({ type: z.string().max(64).optional(), tab: z.enum(['jobs', 'templates']).optional() });

/**
 * `/core/imports?type=PAY_INPUT_IMPORT`: other modules link here, pre-filtered on their import type;
 * `?tab=templates` opens the template catalogue.
 */
export const importsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/imports',
  validateSearch: importsSearch,
  beforeLoad: requirePermission(P.IMPORT_VIEW),
  component: function ImportsRoute() {
    const { type, tab } = importsRoute.useSearch();
    return <ImportsPage initialType={type} initialTab={tab} />;
  },
});

export const importJobRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/imports/$jobId',
  beforeLoad: requirePermission(P.IMPORT_VIEW),
  component: function ImportJobRoute() {
    return <ImportJobPage jobId={importJobRoute.useParams().jobId} />;
  },
});

export const importsRoutes = [importsRoute, importJobRoute];
