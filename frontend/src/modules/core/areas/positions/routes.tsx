import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { PositionsPage } from './PositionsPage';

/** Positions and headcount (BR-CORE-022..024). The path is linked from `menu.ts`; keep it. */
export const positionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/positions',
  beforeLoad: requirePermission(P.POSITION_VIEW),
  component: PositionsPage,
});

export const positionsRoutes = [positionsRoute];
