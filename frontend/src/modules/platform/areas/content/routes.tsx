import type { ReactNode } from 'react';
import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { platformRoute } from '../../shell';
import { PlatformRoles as R } from '../../menu';
import { requirePlatformRole } from './shared/operator';
import { LegalPacksPage } from './legal-packs/LegalPacksPage';
import { LegalPackDetailPage } from './legal-packs/LegalPackDetailPage';
import { TemplatesPage } from './templates/TemplatesPage';
import { TemplateDetailPage } from './templates/TemplateDetailPage';
import { MasterDataPage } from './master-data/MasterDataPage';
import { MasterDataDetailPage } from './master-data/MasterDataDetailPage';
import { SupportGrantsPage } from './support/SupportGrantsPage';
import { BreakGlassPage } from './support/BreakGlassPage';
import { BreakGlassRequestsPage } from './support/BreakGlassRequestsPage';
import { SupportDeskPage } from './support/SupportDeskPage';
import { PlatformAuditPage } from './audit/PlatformAuditPage';
import { IncidentsPage } from './privacy/IncidentsPage';
import { IncidentDetailPage } from './privacy/IncidentDetailPage';
import { RetentionPoliciesPage } from './privacy/RetentionPoliciesPage';
import './i18n';

/** Role sets of the content routes; they mirror the `@RequiresPlatformRole` of each controller's read endpoints. */
export const ContentRoles = {
  LEGAL: [R.LEGAL_AUTHOR, R.LEGAL_APPROVER, R.LEGAL_PUBLISHER],
  MASTER_DATA: [R.MASTER_DATA_AUTHOR, R.MASTER_DATA_APPROVER],
  SUPPORT_GRANTS: [R.SUPPORT_AGENT],
  BREAK_GLASS: [R.PLATFORM_OPS, R.SECURITY_OFFICER],
  DESK: [R.PLATFORM_OPS],
  AUDIT: [R.SECURITY_OFFICER],
  INCIDENTS: [R.SECURITY_OFFICER],
  RETENTION: [R.LEGAL_PUBLISHER],
};

const route = (path: string, roles: string[], component: () => ReactNode) =>
  createRoute({ getParentRoute: () => platformRoute, path, beforeLoad: requirePlatformRole(...roles), component });

export const legalPacksRoute = route('/legal-packs', ContentRoles.LEGAL, LegalPacksPage);
export const legalPackDetailRoute = route('/legal-packs/$packId', ContentRoles.LEGAL, function LegalPackDetailRoute() {
  const { packId } = legalPackDetailRoute.useParams() as { packId: string };
  return <LegalPackDetailPage packId={packId} />;
});
export const templatesRoute = route('/statutory-templates', ContentRoles.LEGAL, TemplatesPage);
export const templateDetailRoute = route('/statutory-templates/$templateId', ContentRoles.LEGAL, function TemplateDetailRoute() {
  const { templateId } = templateDetailRoute.useParams() as { templateId: string };
  return <TemplateDetailPage templateId={templateId} />;
});
export const masterDataRoute = route('/master-data', ContentRoles.MASTER_DATA, MasterDataPage);
export const masterDataDetailRoute = route('/master-data/$releaseId', ContentRoles.MASTER_DATA, function MasterDataDetailRoute() {
  const { releaseId } = masterDataDetailRoute.useParams() as { releaseId: string };
  return <MasterDataDetailPage releaseId={releaseId} />;
});
export const supportGrantsRoute = route('/support/grants', ContentRoles.SUPPORT_GRANTS, SupportGrantsPage);
export const breakGlassRoute = route('/support/break-glass', ContentRoles.BREAK_GLASS, BreakGlassPage);
export const breakGlassRequestsRoute = route('/support/break-glass/requests', ContentRoles.BREAK_GLASS, BreakGlassRequestsPage);
export const supportDeskRoute = route('/support/desk', ContentRoles.DESK, SupportDeskPage);
export const platformAuditRoute = route('/audit', ContentRoles.AUDIT, PlatformAuditPage);
export const incidentsRoute = route('/incidents', ContentRoles.INCIDENTS, IncidentsPage);
export const incidentDetailRoute = route('/incidents/$incidentId', ContentRoles.INCIDENTS, function IncidentDetailRoute() {
  const { incidentId } = incidentDetailRoute.useParams() as { incidentId: string };
  return <IncidentDetailPage incidentId={incidentId} />;
});
export const retentionRoute = route('/retention', ContentRoles.RETENTION, RetentionPoliciesPage);

export const routes: AnyRoute[] = [
  legalPacksRoute,
  legalPackDetailRoute,
  templatesRoute,
  templateDetailRoute,
  masterDataRoute,
  masterDataDetailRoute,
  supportGrantsRoute,
  breakGlassRoute,
  breakGlassRequestsRoute,
  supportDeskRoute,
  platformAuditRoute,
  incidentsRoute,
  incidentDetailRoute,
  retentionRoute,
];
