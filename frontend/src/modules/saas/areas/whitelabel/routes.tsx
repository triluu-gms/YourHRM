import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { WhiteLabelPage } from './WhiteLabelPage';
import './i18n';

/** Branding and domains (BR-SAAS-029/030). Path matches `index.ts`. */
export const whiteLabelRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/white-label',
  beforeLoad: requirePermission(P.WHITE_LABEL_VIEW),
  component: WhiteLabelPage,
});

export const whiteLabelRouteList: AnyRoute[] = [whiteLabelRoute];
