import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { FormulasPage } from './FormulasPage';
import { FormulaDetailPage } from './FormulaDetailPage';
import { LookupTablesPage } from './LookupTablesPage';
import { LookupTableDetailPage } from './LookupTableDetailPage';
import { LegalValuesPage } from './LegalValuesPage';
import './i18n';

/** Formulas, lookup tables, legal values. Paths match `menu.ts` (`pay-formulas`, `pay-lookup-tables`, `pay-legal-values`). */
export const formulasRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/formulas',
  beforeLoad: requirePermission(P.FORMULA_VIEW),
  component: FormulasPage,
});

export const formulaDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/formulas/$formulaId',
  beforeLoad: requirePermission(P.FORMULA_VIEW),
  component: function FormulaDetailRoute() {
    return <FormulaDetailPage formulaId={formulaDetailRoute.useParams().formulaId} />;
  },
});

export const lookupTablesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/lookup-tables',
  beforeLoad: requirePermission(P.FORMULA_VIEW),
  component: LookupTablesPage,
});

export const lookupTableDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/lookup-tables/$tableId',
  beforeLoad: requirePermission(P.FORMULA_VIEW),
  component: function LookupTableDetailRoute() {
    return <LookupTableDetailPage tableId={lookupTableDetailRoute.useParams().tableId} />;
  },
});

/** The backend guards legal values with `pay.component.view`. */
export const legalValuesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/legal-values',
  beforeLoad: requirePermission(P.COMPONENT_VIEW),
  component: LegalValuesPage,
});

export const formulasRoutes: AnyRoute[] = [formulasRoute, formulaDetailRoute, lookupTablesRoute, lookupTableDetailRoute, legalValuesRoute];
