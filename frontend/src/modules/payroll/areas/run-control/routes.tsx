import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { CloseRulesPage } from './CloseRulesPage';
import { BonusRulesPage } from './BonusRulesPage';
import './i18n';

/** Dev2 pay-p2: close rules (BR-PAY-080) and 13th-month / Tết bonus rules (BR-PAY-070/077 P2). Paths match `menu.ts`. */
export const closeRulesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/close-rules',
  beforeLoad: requirePermission(P.CLOSE_RULE_VIEW),
  component: CloseRulesPage,
});

export const bonusRulesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/bonus-rules',
  beforeLoad: requirePermission(P.BONUS_RULE_VIEW),
  component: BonusRulesPage,
});

export const runControlRoutes: AnyRoute[] = [closeRulesRoute, bonusRulesRoute];
