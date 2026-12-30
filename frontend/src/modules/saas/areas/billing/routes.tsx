import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute, rootRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { SubscriptionPage } from './SubscriptionPage';
import { InvoicesPage } from './InvoicesPage';
import { UsagePage } from './UsagePage';
import { OwnershipPage } from './OwnershipPage';
import { SignupPage } from './SignupPage';
import { BILLING_PATHS } from './paths';
import './i18n';

/** Tenant billing screens. Paths match `index.ts` (menu). */
export const subscriptionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: BILLING_PATHS.subscription,
  beforeLoad: requirePermission(P.BILLING_VIEW),
  component: SubscriptionPage,
});

export const invoicesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: BILLING_PATHS.invoices,
  beforeLoad: requirePermission(P.BILLING_VIEW),
  component: InvoicesPage,
});

export const usageRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: BILLING_PATHS.usage,
  beforeLoad: requirePermission(P.BILLING_VIEW),
  component: UsagePage,
});

/** Open to every signed-in user: the addressee of an offer accepts it here; only the owner may start one. */
export const ownershipRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: BILLING_PATHS.ownership,
  component: OwnershipPage,
});

/** Public: a prospect has no account yet. Hangs under the root, next to `/login`. */
export const signupRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: BILLING_PATHS.signup,
  component: SignupPage,
});

export const billingAdminRoutes: AnyRoute[] = [subscriptionRoute, invoicesRoute, usageRoute, ownershipRoute];
export const billingPublicRouteList: AnyRoute[] = [signupRoute];
