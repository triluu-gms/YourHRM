import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { DocumentsPage } from './DocumentsPage';
import { DocumentTemplatesPage } from './DocumentTemplatesPage';
import { DocumentRetentionPage } from './DocumentRetentionPage';

/** Documents and templates (BR-CORE-100..102). The paths are linked from `menu.ts`; keep them. */
export const documentsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/documents',
  // no permission of its own: the document types are reference data, and every file is checked on its owner record
  component: DocumentsPage,
});
export const documentTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/document-templates',
  beforeLoad: requirePermission(P.DOCUMENT_TEMPLATE_VIEW),
  component: DocumentTemplatesPage,
});

/** Document retention: classes, due documents, legal hold and the archive / purge run (BR-CORE-104). */
export const documentRetentionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/documents/retention',
  beforeLoad: requirePermission(P.DOCUMENT_RETENTION_MANAGE),
  component: DocumentRetentionPage,
});

export const documentsRoutes = [documentsRoute, documentTemplatesRoute, documentRetentionRoute];
