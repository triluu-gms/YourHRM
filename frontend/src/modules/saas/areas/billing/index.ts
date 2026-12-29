import type { ComponentType } from 'react';
import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { billingAdminRoutes, billingPublicRouteList } from './routes';
import { BillingHeaderWidget } from './Banners';
import { BILLING_PATHS } from './paths';

/**
 * Tenant Owner billing (EP-SAAS-10): subscription and plan change, usage, invoices / payments / credit balance,
 * ownership transfer, and the public trial sign-up. This slice owns everything under `areas/billing/`.
 */
export const billingMenu: MenuEntry[] = [
  {
    key: 'saas-billing',
    labelKey: 'nav.saas.billing.group',
    icon: 'wallet',
    workspace: 'system',
    children: [
      { key: 'saas-billing-subscription', labelKey: 'nav.saas.billing.subscription', path: BILLING_PATHS.subscription, permissions: [P.BILLING_VIEW] },
      { key: 'saas-billing-invoices', labelKey: 'nav.saas.billing.invoices', path: BILLING_PATHS.invoices, permissions: [P.BILLING_VIEW] },
      { key: 'saas-billing-usage', labelKey: 'nav.saas.billing.usage', path: BILLING_PATHS.usage, permissions: [P.BILLING_VIEW] },
      { key: 'saas-billing-ownership', labelKey: 'nav.saas.billing.ownership', path: BILLING_PATHS.ownership, permissions: [P.OWNERSHIP_TRANSFER] },
    ],
  },
];

export const billingHeaderWidgets: ComponentType[] = [BillingHeaderWidget];
export const billingRoutes: AnyRoute[] = billingAdminRoutes;
export const billingPublicRoutes: AnyRoute[] = billingPublicRouteList;
