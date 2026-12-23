import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { DocumentCategoriesPage, HrTemplatesPage, RetentionPage } from './AdminPages';
import { LettersPage, MyLettersPage } from './LettersPages';
import { MyEmployeeDocumentsPage } from './MyEmployeeDocumentsPage';
import { CORE_TEMPLATE_VIEW } from './api';

/** Documents area (BR-PPL-131/132/133/154). Paths are linked from `menu.ts`; keep both in step. */
export const documentCategoriesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/document-categories',
  beforeLoad: requirePermission(P.EMPLOYEE_DOCUMENT_VIEW),
  component: DocumentCategoriesPage,
});
export const retentionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/retention',
  beforeLoad: requirePermission(P.RETENTION_EXECUTE),
  component: RetentionPage,
});
export const lettersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/letters',
  beforeLoad: requirePermission(P.LETTER_VIEW),
  component: LettersPage,
});
export const hrTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/document-templates',
  beforeLoad: requirePermission(CORE_TEMPLATE_VIEW),
  component: HrTemplatesPage,
});
export const myLettersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/letters',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyLettersPage,
});
export const myEmployeeDocumentsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/employee-documents',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyEmployeeDocumentsPage,
});

export const documentsRoutes = [
  documentCategoriesRoute,
  retentionRoute,
  lettersRoute,
  hrTemplatesRoute,
  myLettersRoute,
  myEmployeeDocumentsRoute,
];
