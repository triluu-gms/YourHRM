import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { InventoryPage } from './InventoryPage';
import { RetentionRegisterPage } from './RetentionRegisterPage';
import { ConsentPage } from './ConsentPage';
import { DsrInboxPage } from './DsrInboxPage';
import { DsrDetailPage } from './DsrDetailPage';
import { DpiaPage } from './DpiaPage';
import { IncidentsPage } from './IncidentsPage';
import { SecurityPolicyPage } from './SecurityPolicyPage';
import { SsoPage } from './SsoPage';
import { UserSecurityPage } from './UserSecurityPage';
import { EssActivationPage } from './EssActivationPage';
import { SecurityReportPage } from './SecurityReportPage';
import { SupportGrantsPage } from './SupportGrantsPage';
import { OperatorAccessLogPage } from './OperatorAccessLogPage';
import './i18n';

/** Paths of this slice; the menu in `index.ts` uses the same constants. */
export const PRIVACY_PATHS = {
  inventory: '/saas/privacy/inventory',
  retention: '/saas/privacy/retention',
  consents: '/saas/privacy/consents',
  dsr: '/saas/privacy/dsr',
  dpia: '/saas/privacy/dpia',
  incidents: '/saas/privacy/incidents',
  policy: '/saas/security/policy',
  sso: '/saas/security/sso',
  users: '/saas/security/users',
  essActivation: '/saas/security/ess-activation',
  report: '/saas/security/report',
  grants: '/saas/support/grants',
  accessLog: '/saas/support/access-log',
} as const;

const route = (path: string, component: () => React.JSX.Element, ...permissions: string[]) =>
  createRoute({ getParentRoute: () => adminRoute, path, beforeLoad: requirePermission(...permissions), component });

export const dsrDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/privacy/dsr/$requestId',
  beforeLoad: requirePermission(P.PRIVACY_VIEW),
  component: function DsrDetailRoute() {
    return <DsrDetailPage requestId={dsrDetailRoute.useParams().requestId} />;
  },
});

const consentsSearch = z.object({ person: z.string().uuid().optional() });

/** `/saas/privacy/consents?person=<personId>`: People's profile links here to record / withdraw that person's consent. */
export const consentsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: PRIVACY_PATHS.consents,
  validateSearch: consentsSearch,
  beforeLoad: requirePermission(P.PRIVACY_VIEW),
  component: function ConsentsRoute() {
    return <ConsentPage initialPersonId={consentsRoute.useSearch().person} />;
  },
});

export const privacyAreaRoutes: AnyRoute[] = [
  // DPO workspace (EP-SAAS-06)
  route(PRIVACY_PATHS.inventory, InventoryPage, P.PRIVACY_VIEW),
  route(PRIVACY_PATHS.retention, RetentionRegisterPage, P.PRIVACY_VIEW),
  consentsRoute,
  route(PRIVACY_PATHS.dsr, DsrInboxPage, P.PRIVACY_VIEW),
  dsrDetailRoute,
  route(PRIVACY_PATHS.dpia, DpiaPage, P.PRIVACY_VIEW),
  route(PRIVACY_PATHS.incidents, IncidentsPage, P.PRIVACY_VIEW),
  // tenant security administration (EP-SAAS-04)
  route(PRIVACY_PATHS.policy, SecurityPolicyPage, P.IDENTITY_POLICY_VIEW),
  route(PRIVACY_PATHS.sso, SsoPage, P.IDENTITY_POLICY_VIEW),
  route(PRIVACY_PATHS.users, UserSecurityPage, P.USER_SESSION_REVOKE, P.USER_MFA_RESET),
  route(PRIVACY_PATHS.essActivation, EssActivationPage, P.ESS_ACTIVATION_VIEW),
  route(PRIVACY_PATHS.report, SecurityReportPage, P.SECURITY_REPORT_VIEW),
  // support access, tenant side (EP-SAAS-03)
  route(PRIVACY_PATHS.grants, SupportGrantsPage, P.SUPPORT_GRANT_VIEW),
  route(PRIVACY_PATHS.accessLog, OperatorAccessLogPage, P.OPERATOR_ACCESS_LOG_VIEW),
];
