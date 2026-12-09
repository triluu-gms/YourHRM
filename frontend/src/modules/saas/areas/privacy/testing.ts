import type { Me } from '@/shared/auth';
import { meFixture } from '@/test/fixtures';
import { SaasPermissions } from '../../permissions';

/** The `/me` fixture with the given SaaS permission codes (tenant-wide); every SaaS code when none is given. */
export function meSaas(...codes: string[]): Me {
  const list = codes.length > 0 ? codes : Object.values(SaasPermissions);
  return {
    ...meFixture,
    permissions: list.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  };
}
