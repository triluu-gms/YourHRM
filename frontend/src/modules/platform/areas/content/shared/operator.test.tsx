import { describe, expect, it } from 'vitest';
import { isRedirect } from '@tanstack/react-router';
import { server } from '@/test/server';
import { testQueryClient } from '@/test/render';
import { PlatformRoles as R } from '../../../menu';
import { contentMenu } from '..';
import { hasRole, requirePlatformRole } from './operator';
import { operatorWith } from './testing';

describe('operator roles', () => {
  it('lets an operator holding any of the roles through and sends the others to the console home', async () => {
    server.use(operatorWith(R.SUPPORT_AGENT));
    const queryClient = testQueryClient();
    await expect(requirePlatformRole(R.SUPPORT_AGENT, R.PLATFORM_OPS)({ context: { queryClient } })).resolves.toBeUndefined();
    const refused = await requirePlatformRole(R.SECURITY_OFFICER)({ context: { queryClient } }).catch((e: unknown) => e);
    expect(isRedirect(refused)).toBe(true);
  });

  it('matches roles and gives every menu entry its roles', () => {
    expect(hasRole({ operatorId: 'o', roles: ['LEGAL_AUTHOR'], menu: [] }, 'LEGAL_APPROVER', 'LEGAL_AUTHOR')).toBe(true);
    expect(hasRole(undefined, 'LEGAL_AUTHOR')).toBe(false);
    const leaves = contentMenu.flatMap((e) => e.children ?? [e]);
    expect(leaves.every((e) => e.path?.startsWith('/platform/') && (e.roles?.length ?? 0) > 0)).toBe(true);
  });
});
