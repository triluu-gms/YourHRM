import type { ShellRegistry } from '@/shared/navigation';
import './common-i18n';
import { privacyMenu, privacyRoutes } from './areas/privacy';
import { filesMenu, filesRoutes } from './areas/files';
import { goliveHeaderWidgets, goliveMenu, goliveRoutes } from './areas/golive';
import { essMenu, essPublicRoutes, essRoutes } from './areas/ess';
import { billingHeaderWidgets, billingMenu, billingPublicRoutes, billingRoutes } from './areas/billing';
import { lifecycleMenu, lifecycleRoutes } from './areas/lifecycle';
import { integrationMenu, integrationRoutes } from './areas/integration';
import { analyticsMenu, analyticsRoutes } from './areas/analytics';
import { formLayoutsMenu, formLayoutsRoutes } from './areas/forms';
import { ProductBrand, useBrandColor, whiteLabelMenu, whiteLabelRoutes } from './areas/whitelabel';
import { pwaHeaderWidgets } from './areas/pwa';

/** What the SaaS Platform module plugs into the tenant app: menu + routes under the admin shell. */
export const saasRegistry: Partial<ShellRegistry> = {
  menu: [
    ...privacyMenu,
    ...filesMenu,
    ...goliveMenu,
    ...essMenu,
    ...billingMenu,
    ...lifecycleMenu,
    ...integrationMenu,
    ...analyticsMenu,
    ...whiteLabelMenu,
    ...formLayoutsMenu,
  ],
  headerWidgets: [...pwaHeaderWidgets, ...goliveHeaderWidgets, ...billingHeaderWidgets],
  productBrand: ProductBrand,
  useBrandColor,
};

export const saasRoutes = [
  ...privacyRoutes,
  ...filesRoutes,
  ...goliveRoutes,
  ...essRoutes,
  ...billingRoutes,
  ...lifecycleRoutes,
  ...integrationRoutes,
  ...analyticsRoutes,
  ...whiteLabelRoutes,
  ...formLayoutsRoutes,
];

/** Public routes (no session) next to `/login`: the former-employee code sign-in (US-SAAS-027), the trial sign-up (BR-SAAS-004). */
export const saasPublicRoutes = [...essPublicRoutes, ...billingPublicRoutes];
