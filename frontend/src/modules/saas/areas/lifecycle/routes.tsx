import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { OffboardingPage } from './OffboardingPage';
import { LegalHoldsPage } from './LegalHoldsPage';
import { RetentionRunsPage } from './RetentionRunsPage';
import { SandboxPage } from './SandboxPage';
import './i18n';

/** Paths of this slice; the menu in `index.ts` uses the same constants. */
export const LIFECYCLE_PATHS = {
  offboarding: '/saas/offboarding',
  holds: '/saas/privacy/legal-holds',
  retentionRuns: '/saas/privacy/retention-runs',
  sandbox: '/saas/sandbox',
} as const;

const route = (path: string, component: () => React.JSX.Element, ...permissions: string[]) =>
  createRoute({ getParentRoute: () => adminRoute, path, beforeLoad: requirePermission(...permissions), component });

export const lifecycleAreaRoutes: AnyRoute[] = [
  route(LIFECYCLE_PATHS.offboarding, OffboardingPage, P.OFFBOARDING_VIEW),
  route(LIFECYCLE_PATHS.holds, LegalHoldsPage, P.PRIVACY_VIEW),
  route(LIFECYCLE_PATHS.retentionRuns, RetentionRunsPage, P.PRIVACY_VIEW),
  route(LIFECYCLE_PATHS.sandbox, SandboxPage, P.SANDBOX_CREATE),
];
