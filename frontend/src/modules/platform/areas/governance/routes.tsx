import type { ReactNode } from 'react';
import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { platformRoute } from '../../shell';
import { PlatformRoles as R } from '../../menu';
import { requirePlatformRole } from '../console/session';
import { FeatureFlagsPage } from './FeatureFlagsPage';
import './i18n';

/** Role sets of the governance routes; they mirror the `@RequiresPlatformRole` of each controller. */
export const GovernanceRoles = {
  FLAGS: [R.PLATFORM_OPS],
};

const route = (path: string, roles: string[], component: () => ReactNode) =>
  createRoute({ getParentRoute: () => platformRoute, path, beforeLoad: requirePlatformRole(...roles), component });

export const flagsRoute = route('/ops/flags', GovernanceRoles.FLAGS, FeatureFlagsPage);

export const governanceRouteList: AnyRoute[] = [flagsRoute];
