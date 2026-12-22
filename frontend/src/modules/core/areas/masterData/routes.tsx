import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { MasterDataPage } from './MasterDataPage';
import { ReleaseNoticePage, ReleaseNoticesPage } from './ReleaseNoticesPage';
import { ExchangeRatesPage } from './ExchangeRatesPage';
import './i18n';

/**
 * Global master data browser (BR-CORE-080..082). The endpoints are read-only reference data every signed-in user
 * may read (`@PublicEndpoint`), so the route needs no permission. The path is linked from `menu.ts`; keep it.
 */
export const masterDataRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/master-data',
  component: MasterDataPage,
});

/** Release notices (BR-CORE-087); the release notification deep-links to `/core/master-data/releases/<releaseNo>`. */
export const releaseNoticesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/master-data/releases',
  beforeLoad: requirePermission(P.MASTER_DATA_RELEASE_VIEW),
  component: ReleaseNoticesPage,
});

export const releaseNoticeRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/master-data/releases/$releaseNo',
  beforeLoad: requirePermission(P.MASTER_DATA_RELEASE_VIEW),
  component: function ReleaseNoticeRoute() {
    return <ReleaseNoticePage releaseNo={releaseNoticeRoute.useParams().releaseNo} />;
  },
});

/** Exchange rates (BR-CORE-088); changes need `core.exchange_rate.update` (checked on the page). */
export const exchangeRatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/master-data/exchange-rates',
  beforeLoad: requirePermission(P.EXCHANGE_RATE_VIEW),
  component: ExchangeRatesPage,
});

export const masterDataRoutes = [masterDataRoute, releaseNoticesRoute, releaseNoticeRoute, exchangeRatesRoute];
