import { createRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { AuditPage } from './AuditPage';
import './i18n';

const uuid = z.string().uuid();
const auditSearch = z.object({
  module: z.string().max(16).optional(),
  objectType: z.string().max(64).optional(),
  objectId: uuid.optional(),
  userId: uuid.optional(),
  correlationId: z.string().max(128).optional(),
});

/**
 * Audit log area (BR-CORE-093). The path is linked from `menu.ts`. Other screens may deep-link a record's history:
 * `/core/audit?module=hr&objectType=employment&objectId=<uuid>` (or `?userId=` / `?correlationId=`).
 */
export const auditRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/audit',
  validateSearch: auditSearch,
  beforeLoad: requirePermission(P.AUDIT_VIEW),
  component: function AuditRoute() {
    const s = auditRoute.useSearch();
    const pinpoint = Boolean(s.objectId || s.userId || s.correlationId);
    const given = stripEmpty(s);
    if (Object.keys(given).length === 0) return <AuditPage />;
    // a record's or a user's history spans its whole life: no date range (the backend bounds it at 10 years)
    return <AuditPage initial={pinpoint ? { from: undefined, to: undefined, ...given } : given} />;
  },
});

function stripEmpty<T extends Record<string, unknown>>(o: T): Partial<T> {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined && v !== '')) as Partial<T>;
}

export const auditRoutes = [auditRoute];
