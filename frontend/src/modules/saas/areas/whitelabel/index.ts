import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { whiteLabelRouteList } from './routes';

export { ProductBrand, useBrandColor } from './ProductBrand';

/**
 * White-label slice (Phase 2): branding in the shell (product name, logo, colour), sender domain and custom domain
 * (BR-SAAS-029/030). Label is `common:nav.saas.whiteLabel` (`modules/saas/i18n`).
 */
export const whiteLabelMenu: MenuEntry[] = [
  {
    key: 'saas-white-label',
    labelKey: 'nav.saas.whiteLabel',
    icon: 'global',
    workspace: 'system',
    path: '/saas/white-label',
    permissions: [P.WHITE_LABEL_VIEW],
  },
];

export const whiteLabelRoutes: AnyRoute[] = whiteLabelRouteList;
