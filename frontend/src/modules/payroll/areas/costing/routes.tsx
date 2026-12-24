import type { ReactElement } from 'react';
import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { CostAllocationPage } from './CostAllocationPage';
import { StarterTemplatePage } from './StarterTemplatePage';
import { FxPoliciesPage, NetScopeRulesPage } from './RulesPages';
import { CostEstimatePage } from './CostEstimatePage';
import './i18n';

/** Payroll phase 2 Dev1 pages (BR-PAY-011/013/021/114/124). Paths match `menu.ts`. */
const page = (path: string, permission: string, component: () => ReactElement) =>
  createRoute({ getParentRoute: () => adminRoute, path, beforeLoad: requirePermission(permission), component });

export const costingRoutes: AnyRoute[] = [
  page('/payroll/cost-allocation', P.COSTALLOC_VIEW, CostAllocationPage),
  page('/payroll/starter-template', P.TEMPLATE_APPLY, StarterTemplatePage),
  page('/payroll/fx-policies', P.FX_VIEW, FxPoliciesPage),
  page('/payroll/net-scope-rules', P.COMPONENT_VIEW, NetScopeRulesPage),
  page('/payroll/cost-estimate', P.ESTIMATE_RUN, CostEstimatePage),
];
