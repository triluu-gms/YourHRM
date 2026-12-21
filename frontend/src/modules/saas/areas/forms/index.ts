import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { formLayoutsRouteList } from './routes';

/**
 * Form customisation slice (Phase 2, BR-SAAS-028): the forms modules register in the shell (`customizableForms`).
 * Label is `common:nav.saas.formLayouts` (`modules/saas/i18n`).
 */
export const formLayoutsMenu: MenuEntry[] = [
  {
    key: 'saas-form-layouts',
    labelKey: 'nav.saas.formLayouts',
    icon: 'file',
    workspace: 'system',
    path: '/saas/form-layouts',
    permissions: [P.FORM_LAYOUT_VIEW],
  },
];

export const formLayoutsRoutes: AnyRoute[] = formLayoutsRouteList;
