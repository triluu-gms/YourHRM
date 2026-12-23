import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import {
  TENANT_LIST_CODE,
  canApply,
  customFieldProblems,
  parseBundle,
  valueAddBlocker,
  type CodeListView,
  type ImportResult,
} from './p2Api';
import { CodeListsPage } from './CodeListsPage';
import { ConfigTransferPage } from './ConfigTransferPage';

describe('configuration p2 helpers', () => {
  it('checks tenant list codes and who may add values', () => {
    expect(TENANT_LIST_CODE.test('T_SHIRT_SIZE')).toBe(true);
    expect(TENANT_LIST_CODE.test('SHIRT')).toBe(false);
    expect(valueAddBlocker({ origin: 'TENANT', statutory: false, tenantExtensible: false })).toBeNull();
    expect(valueAddBlocker({ origin: 'VENDOR', statutory: true, tenantExtensible: true })).toBe('statutory');
    expect(valueAddBlocker({ origin: 'VENDOR', statutory: false, tenantExtensible: false })).toBe('not-extensible');
  });

  it('mirrors the personal-data rules of custom fields', () => {
    expect(customFieldProblems({ dataType: 'TEXT', piiClass: 'P1' })).toEqual([]);
    expect(customFieldProblems({ dataType: 'CODE', piiClass: 'P3', reportable: true })).toEqual([
      'code-list-required',
      'view-permission-required',
      'p3-not-reportable',
      'p3-code',
      'mask-required',
    ]);
  });

  it('parses bundles and decides whether a plan can be applied', () => {
    expect(parseBundle('not json')).toBeNull();
    expect(parseBundle('{"format":"other","sections":{}}')).toBeNull();
    expect(parseBundle('{"format":"yourhrm.core.config","formatVersion":1,"sections":{}}')).not.toBeNull();
    const item = (action: ImportResult['items'][number]['action']) => ({ section: 'ROLES' as const, key: 'X', action });
    expect(canApply({ items: [item('CREATE'), item('UNCHANGED')] })).toBe(true);
    expect(canApply({ items: [item('CREATE'), item('ERROR')] })).toBe(false);
    expect(canApply({ items: [item('UNCHANGED')] })).toBe(false);
  });
});

describe('CodeListsPage', () => {
  const lists: CodeListView[] = [
    { listCode: 'ETHNICITY', nameVi: 'Dân tộc', nameEn: 'Ethnicity', origin: 'VENDOR', tenantExtensible: false, statutory: true, active: true },
    { listCode: 'T_SHIRT_SIZE', nameVi: 'Cỡ áo', nameEn: 'Shirt size', origin: 'TENANT', tenantExtensible: true, statutory: false, active: true, version: 0 },
  ];

  it('explains why a statutory list takes no values and switches a vendor value off', async () => {
    const deactivated: string[] = [];
    server.use(
      http.get(`${API}/core/code-list-admin`, () => HttpResponse.json(lists)),
      http.get(`${API}/core/code-list-admin/ETHNICITY/values`, () =>
        HttpResponse.json([{ id: 'v1', valueCode: 'KINH', labelVi: 'Kinh', labelEn: 'Kinh', sortOrder: 1, active: true, origin: 'VENDOR', version: 0 }]),
      ),
      http.post(`${API}/core/code-list-admin/ETHNICITY/values/:code/deactivate`, ({ params }) => {
        deactivated.push(params.code as string);
        return HttpResponse.json({});
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CodeListsPage />, { path: '/core/code-lists' });

    await user.click(await screen.findByText('ETHNICITY'));
    expect(await screen.findByText('Statutory list: values can be switched off, never added.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add value' })).toBeDisabled();
    const row = (await screen.findByText('KINH')).closest('tr')!;
    await user.click(within(row).getByRole('button', { name: 'Switch off' }));
    await user.click(await screen.findByRole('button', { name: /ok|yes|confirm|đồng ý/i }));
    await waitFor(() => expect(deactivated).toEqual(['KINH']));
  }, 20_000);
});

describe('ConfigTransferPage', () => {
  it('lists the transfer history', async () => {
    server.use(
      http.get(`${API}/core/config-transfer/history`, () =>
        HttpResponse.json([
          {
            id: 'h1',
            direction: 'IMPORT',
            sections: ['ROLES', 'SETTINGS'],
            sourceEnv: 'UAT',
            bundleSha256: 'abcdef0123456789'.repeat(4),
            dryRun: true,
            createdAt: '2026-12-22T02:00:00Z',
          },
        ]),
      ),
    );
    await changeLanguage('en');
    renderPage(<ConfigTransferPage />, { path: '/core/config-transfer' });
    const row = (await screen.findByText('UAT')).closest('tr')!;
    expect(within(row).getByText('Import')).toBeInTheDocument();
    expect(within(row).getByText('Dry run')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Dry run' })).toBeDisabled();
  }, 20_000);
});
