import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { SiRetroPage } from './SiRetroPage';
import { SiDebtPage } from './SiDebtPage';
import { PriorIncomePage } from './PriorIncomePage';
import { PitRetroPage } from './PitRetroPage';
import { PitSignPage } from './PitSignPage';
import './i18n';

/** Dev3 pay-p2 statutory screens (BR-PAY-048, 049, 063, 064, 059 P2). Paths match `menu.ts`. */
export const siRetroRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/si-retro',
  beforeLoad: requirePermission(P.SI_RETRO),
  component: SiRetroPage,
});

export const siDebtRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/si-debts',
  beforeLoad: requirePermission(P.SI_DEBT_VIEW),
  component: SiDebtPage,
});

export const priorIncomeRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pit/prior-income',
  beforeLoad: requirePermission(P.PIT_VIEW),
  component: PriorIncomePage,
});

export const pitRetroRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pit/retro',
  beforeLoad: requirePermission(P.PIT_VIEW),
  component: PitRetroPage,
});

export const pitSignRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pit/sign',
  beforeLoad: requirePermission(P.PIT_DECLARATION),
  component: PitSignPage,
});

export const statutory2Routes: AnyRoute[] = [siRetroRoute, siDebtRoute, priorIncomeRoute, pitRetroRoute, pitSignRoute];
