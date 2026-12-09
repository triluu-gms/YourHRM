import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';

/** Tests only: the fixture user holding exactly these codes (the shared fixture has no SaaS code). */
export function meSaas(...codes: string[]): Me {
  return {
    ...meFixture,
    permissions: codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  };
}
