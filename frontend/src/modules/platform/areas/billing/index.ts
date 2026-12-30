import type { AnyRoute } from '@tanstack/react-router';
import type { PlatformMenuEntry } from '../../menu';
import { BillingRoles } from './common';
import { billingRouteList } from './routes';

/**
 * Commercial & billing back-office (EP-SAAS-10): catalogue, invoices and e-invoices, payments / reconciliation /
 * credit balance, trials and sign-ups, ownership transfers. This slice owns everything under `areas/billing/`.
 */
export const billingMenu: PlatformMenuEntry[] = [
  {
    key: 'platform-billing',
    labelKey: 'nav.billing.group',
    icon: 'bank',
    roles: [...BillingRoles.VIEW],
    children: [
      { key: 'platform-billing-invoices', labelKey: 'nav.billing.invoices', path: '/platform/billing/invoices', roles: [...BillingRoles.VIEW] },
      { key: 'platform-billing-payments', labelKey: 'nav.billing.payments', path: '/platform/billing/payments', roles: [...BillingRoles.VIEW] },
      { key: 'platform-billing-catalogue', labelKey: 'nav.billing.catalogue', path: '/platform/billing/catalogue', roles: [...BillingRoles.EDIT] },
      { key: 'platform-billing-trials', labelKey: 'nav.billing.trials', path: '/platform/billing/trials', roles: [...BillingRoles.VIEW] },
      { key: 'platform-billing-ownership', labelKey: 'nav.billing.ownership', path: '/platform/billing/ownership-transfers', roles: [...BillingRoles.VIEW] },
      { key: 'platform-billing-series', labelKey: 'nav.billing.series', path: '/platform/billing/einvoice-series', roles: [...BillingRoles.VIEW] },
    ],
  },
];

export const billingRoutes: AnyRoute[] = billingRouteList;
