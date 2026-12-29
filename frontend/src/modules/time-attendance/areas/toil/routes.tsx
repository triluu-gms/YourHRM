import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { ToilPage } from './ToilPage';
import './i18n';

const search = z.object({ employmentId: z.string().uuid().optional() });

/** `/attendance/toil?employmentId=…` — TOIL balance, ledger, adjustment and expiry (BR-ATT-050, Dev3 ta-p2). */
export const toilRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/toil',
  validateSearch: search,
  beforeLoad: requirePermission(P.TOIL_VIEW),
  component: function ToilRoute() {
    const s = toilRoute.useSearch();
    const navigate = toilRoute.useNavigate();
    return (
      <ToilPage
        employmentId={s.employmentId}
        onEmploymentChange={(employmentId) => void navigate({ search: { employmentId }, replace: true })}
      />
    );
  },
});

export const toilRoutes: AnyRoute[] = [toilRoute];
