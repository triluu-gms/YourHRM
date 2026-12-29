import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { platformRoute } from '../../shell';
import { requirePlatformRole } from '../console/session';
import { BillingRoles } from './common';
import { InvoicesPage } from './InvoicesPage';
import { PaymentsPage } from './PaymentsPage';
import { CataloguePage } from './CataloguePage';
import { TrialsPage } from './TrialsPage';
import { OwnershipPage } from './OwnershipPage';
import { SeriesPage } from './SeriesPage';
import './i18n';

/** Billing routes under `/platform/billing`; roles match the backend's `@RequiresPlatformRole`. */
const route = (path: string, roles: readonly string[], component: () => React.ReactNode) =>
  createRoute({ getParentRoute: () => platformRoute, path, beforeLoad: requirePlatformRole(...roles), component });

export const BILLING_PATHS = {
  invoices: '/billing/invoices',
  payments: '/billing/payments',
  catalogue: '/billing/catalogue',
  trials: '/billing/trials',
  ownership: '/billing/ownership-transfers',
  series: '/billing/einvoice-series',
} as const;

export const billingRouteList: AnyRoute[] = [
  route(BILLING_PATHS.invoices, BillingRoles.VIEW, InvoicesPage),
  route(BILLING_PATHS.payments, BillingRoles.VIEW, PaymentsPage),
  route(BILLING_PATHS.catalogue, BillingRoles.EDIT, CataloguePage),
  route(BILLING_PATHS.trials, BillingRoles.VIEW, TrialsPage),
  route(BILLING_PATHS.ownership, BillingRoles.VIEW, OwnershipPage),
  route(BILLING_PATHS.series, BillingRoles.VIEW, SeriesPage),
];
