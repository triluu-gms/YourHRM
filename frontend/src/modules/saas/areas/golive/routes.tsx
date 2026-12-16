import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { GoLivePlansPage } from './GoLivePlansPage';
import { GoLivePlanPage, PLAN_TABS } from './GoLivePlanPage';
import { TenantSettingsPage } from './TenantSettingsPage';
import { JobsPage } from './JobsPage';
import { SupportTicketPage, SupportTicketsPage } from './SupportTicketsPage';
import { NoticesPage } from './NoticesPage';
import { FeatureTogglesPage } from './FeatureTogglesPage';
import { MailSettingsPage } from './MailSettingsPage';
import { ProvenancePage } from './ProvenancePage';
import { OnboardingPage } from './OnboardingPage';
import './i18n';

/** Go-live (EP-SAAS-09) and tenant operations (EP-SAAS-01/10). Paths match `index.ts` (menu). */
export const goLivePlansRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/go-live',
  validateSearch: z.object({ tab: z.enum(['plans', 'catalogue']).optional() }),
  beforeLoad: requirePermission(P.GOLIVE_VIEW),
  component: function GoLivePlansRoute() {
    return <GoLivePlansPage initialTab={goLivePlansRoute.useSearch().tab} />;
  },
});

export const goLivePlanRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/go-live/$planId',
  validateSearch: z.object({ tab: z.enum(PLAN_TABS).optional() }),
  beforeLoad: requirePermission(P.GOLIVE_VIEW),
  component: function GoLivePlanRoute() {
    const { planId } = goLivePlanRoute.useParams();
    return <GoLivePlanPage key={planId} planId={planId} initialTab={goLivePlanRoute.useSearch().tab} />;
  },
});

export const tenantSettingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/tenant-settings',
  beforeLoad: requirePermission(P.TENANT_SETTINGS_UPDATE),
  component: TenantSettingsPage,
});

export const jobsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/jobs',
  beforeLoad: requirePermission(P.JOB_VIEW),
  component: JobsPage,
});

export const ticketsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/support-tickets',
  beforeLoad: requirePermission(P.SUPPORT_TICKET_VIEW),
  component: SupportTicketsPage,
});

export const ticketRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/support-tickets/$ticketId',
  beforeLoad: requirePermission(P.SUPPORT_TICKET_VIEW),
  component: function TicketRoute() {
    return <SupportTicketPage ticketId={ticketRoute.useParams().ticketId} />;
  },
});

export const noticesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/notices',
  beforeLoad: requirePermission(P.RELEASE_NOTICE_VIEW),
  component: NoticesPage,
});

export const togglesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/feature-toggles',
  beforeLoad: requirePermission(P.FEATURE_TOGGLE_UPDATE, P.RELEASE_NOTICE_VIEW),
  component: FeatureTogglesPage,
});

export const mailSettingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/mail-settings',
  beforeLoad: requirePermission(P.MAIL_SETTINGS_VIEW),
  component: MailSettingsPage,
});

const provenanceSearch = z.object({
  packVersion: z.coerce.number().int().positive().optional(),
  overrideVersion: z.coerce.number().int().positive().optional(),
  asOf: z.string().regex(/^\d{4}-\d{2}-\d{2}$/).optional(),
  legalEntityId: z.string().uuid().optional(),
});

/** `/saas/legal-provenance?packVersion=7&asOf=2026-11-30&legalEntityId=…`: result screens link here. */
export const provenanceRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/legal-provenance',
  validateSearch: provenanceSearch,
  beforeLoad: requirePermission(P.LEGAL_PARAM_VIEW),
  component: function ProvenanceRoute() {
    return <ProvenancePage initial={provenanceRoute.useSearch()} />;
  },
});

export const onboardingRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/onboarding',
  beforeLoad: requirePermission(P.GOLIVE_VIEW),
  component: OnboardingPage,
});

export const goliveRouteList: AnyRoute[] = [
  onboardingRoute,
  goLivePlansRoute,
  goLivePlanRoute,
  tenantSettingsRoute,
  jobsRoute,
  ticketsRoute,
  ticketRoute,
  noticesRoute,
  togglesRoute,
  mailSettingsRoute,
  provenanceRoute,
];
