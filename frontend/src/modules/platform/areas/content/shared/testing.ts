import { API, HttpResponse, mswHttp as http } from '@/test/server';
import type { OperatorConsole, TenantEntry } from './operator';

/** The signed-in operator of a test. */
export const OPERATOR_ID = '018f0000-0000-7000-8000-00000000a001';
export const OTHER_OPERATOR = '018f0000-0000-7000-8000-00000000a002';
export const TENANT_A = '018f0000-0000-7000-8000-00000000b001';
export const TENANT_B = '018f0000-0000-7000-8000-00000000b002';

/** MSW handler of `GET /platform/console`: the operator session with the given roles. */
export function operatorWith(...roles: string[]) {
  const body: OperatorConsole = { operatorId: OPERATOR_ID, roles, menu: [] };
  return http.get(`${API}/platform/console`, () => HttpResponse.json(body));
}

export const tenantEntry = (id: string, name: string, slug: string): TenantEntry => ({
  id,
  slug,
  name,
  state: 'ACTIVE',
  tier: 'STANDARD',
  createdAt: '2026-01-01T00:00:00Z',
  activatedAt: '2026-01-02T00:00:00Z',
  modules: ['core', 'pay'],
  planCode: 'STD',
  usageMonth: '2026-11-01',
  legalEntities: 1,
  billablePersons: 120,
  openSupportGrants: 0,
});

/** The tenant catalogue (`GET /platform/console/tenants`) with two tenants. */
export const tenantsHandler = http.get(`${API}/platform/console/tenants`, () =>
  HttpResponse.json([tenantEntry(TENANT_A, 'Công ty An Phát', 'anphat'), tenantEntry(TENANT_B, 'Công ty Bình Minh', 'binhminh')]),
);
