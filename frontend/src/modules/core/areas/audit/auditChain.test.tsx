import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { CorePermissions as P } from '../../permissions';
import type { PurgeLogEntry, RetentionPolicy, VerificationView } from './api';
import { AuditVerificationPage, AuditVerificationsPage, issueCount } from './AuditVerificationsPage';
import { AuditRetentionPage, categoriesText } from './AuditRetentionPage';

const OK_ID = '018f0000-0000-7000-8000-0000000007a1';
const BROKEN_ID = '018f0000-0000-7000-8000-0000000007a2';

const tenantWide = (code: string) => ({
  code,
  scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
});

/** The fixture admin plus the given Dev4 permissions. */
const meWithExtra = (...codes: string[]): Me => ({
  ...meFixture,
  permissions: [...meFixture.permissions, ...codes.map(tenantWide)],
});

const report = (over: Partial<VerificationView>): VerificationView => ({
  id: OK_ID,
  trigger: 'SCHEDULED',
  mode: 'INCREMENTAL',
  startedAt: '2026-12-20T18:11:00Z',
  finishedAt: '2026-12-20T18:11:04Z',
  fromSeq: 1000,
  toSeq: 1250,
  lastSealedSeq: 1250,
  unsealedCount: 3,
  breaks: [],
  anchorsChecked: 5,
  anchorMismatches: [],
  wormChecked: 5,
  wormMismatches: [],
  intact: true,
  requestedBy: null,
  ...over,
});

const broken = report({
  id: BROKEN_ID,
  trigger: 'MANUAL',
  mode: 'FULL',
  startedAt: '2026-12-21T02:00:00Z',
  intact: false,
  breaks: [
    { seq: 1101, kind: 'CONTENT', toSeq: null },
    { seq: 1180, kind: 'GAP', toSeq: 1185 },
  ],
  anchorMismatches: [{ date: '2026-12-19', lastSeq: 1120, reason: 'HASH_MISMATCH' }],
  wormMismatches: [{ date: '2026-12-18', lastSeq: 1090, reason: 'WORM_MISSING' }],
  requestedBy: '018f0000-0000-7000-8000-000000000002',
});

beforeEach(async () => {
  await changeLanguage('en');
});

describe('chain verification', { timeout: 30000 }, () => {
  it('counts the problems of a report', () => {
    expect(issueCount(report({}))).toBe(0);
    expect(issueCount(broken)).toBe(4);
  });

  it('lists intact and broken reports and runs a verification on demand', async () => {
    const asked: (string | null)[] = [];
    let verified = 0;
    server.use(
      http.get(`${API}/core/audit/chain/verifications`, ({ request }) => {
        const q = new URL(request.url).searchParams;
        asked.push(q.get('intact'));
        expect(q.get('limit')).toBe('50');
        return HttpResponse.json(verified ? [broken, report({})] : [report({})]);
      }),
      http.post(`${API}/core/audit/chain/verify`, () => {
        verified++;
        return HttpResponse.json({ reportId: BROKEN_ID, intact: false, breaks: broken.breaks, lastSealedSeq: 1250 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<AuditVerificationsPage />, { path: '/core/audit/verifications' });

    expect(await screen.findByText('Intact', { selector: '.ant-tag' })).toBeInTheDocument();
    expect(screen.getByText('Scheduled')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Verify now/ }));
    // the list is refetched and now shows the broken manual report with its 4 problems
    expect(await screen.findByText('Broken', { selector: '.ant-tag' })).toBeInTheDocument();
    const row = screen.getByText('Manual').closest('tr')!;
    expect(within(row).getByText('4')).toBeInTheDocument();
    expect(verified).toBe(1);

    // only the broken reports
    await user.click(screen.getByText('Broken', { selector: '.ant-segmented-item-label' }));
    await waitFor(() => expect(asked).toContain('false'));
  });

  it('shows the breaks and the anchor and WORM mismatches of a report', async () => {
    server.use(
      http.get(`${API}/core/audit/chain/verifications/:id`, ({ params }) => {
        expect(params.id).toBe(BROKEN_ID);
        return HttpResponse.json(broken);
      }),
    );
    renderPage(<AuditVerificationPage id={BROKEN_ID} />, { path: `/core/audit/verifications/${BROKEN_ID}` });

    expect(await screen.findByText('Chain breaks (2)')).toBeInTheDocument();
    expect(screen.getByText('Content changed')).toBeInTheDocument();
    expect(screen.getByText('Sequence gap')).toBeInTheDocument();
    expect(screen.getByText('1.185')).toBeInTheDocument();
    expect(screen.getByText('Anchor hash differs')).toBeInTheDocument();
    expect(screen.getByText('WORM copy missing')).toBeInTheDocument();
    expect(screen.getByText(/The chain does not verify/)).toBeInTheDocument();
  });

  it('labels the report in Vietnamese', async () => {
    await changeLanguage('vi');
    server.use(http.get(`${API}/core/audit/chain/verifications/:id`, () => HttpResponse.json(broken)));
    renderPage(<AuditVerificationPage id={BROKEN_ID} />, { path: `/core/audit/verifications/${BROKEN_ID}` });
    expect(await screen.findByText('Nội dung bị thay đổi')).toBeInTheDocument();
    expect(screen.getByText('Thiếu bản sao WORM')).toBeInTheDocument();
  });
});

const policies: RetentionPolicy[] = [
  {
    category: 'SECURITY',
    floorKey: 'audit.retention.security.years',
    floorYears: 2,
    floorPackVersion: '2026.1',
    tenantYears: null,
    effectiveYears: 2,
    resolved: true,
    descriptionVi: 'Đăng nhập, phân quyền',
    descriptionEn: 'Sign-ins and access changes',
    updatedAt: null,
    updatedBy: null,
  },
  {
    category: 'PAYROLL_ACCOUNTING',
    floorKey: 'audit.retention.payroll.years',
    floorYears: null,
    floorPackVersion: null,
    tenantYears: null,
    effectiveYears: null,
    resolved: false,
    descriptionVi: 'Lương và kế toán',
    descriptionEn: 'Payroll and accounting',
    updatedAt: null,
    updatedBy: null,
  },
];

const purges: PurgeLogEntry[] = [
  {
    id: '018f0000-0000-7000-8000-0000000007c1',
    partitionName: 'audit_event_2019_01',
    periodFrom: '2019-01-01',
    periodTo: '2019-02-01',
    eventCount: 15230,
    minSeq: 1,
    maxSeq: 15230,
    categories: { SECURITY: 15000, GENERAL: 230 },
    purgedAt: '2026-12-01T19:00:00Z',
  },
];

describe('audit retention', { timeout: 30000 }, () => {
  it('formats the purged categories', () => {
    expect(categoriesText({ SECURITY: 1200 }, (c) => c.toLowerCase())).toBe('security: 1.200');
  });

  it('warns about a category without legal floor and shows the purge log', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.AUDIT_RETENTION_VIEW))),
      http.get(`${API}/core/audit/retention`, () => HttpResponse.json(policies)),
      http.get(`${API}/core/audit/retention/purges`, () => HttpResponse.json(purges)),
    );
    renderPage(<AuditRetentionPage />, { path: '/core/audit/retention' });

    expect(await screen.findByText(/Legal floor not available: nothing of these categories is purged/)).toBeInTheDocument();
    expect(screen.getByText('audit_event_2019_01')).toBeInTheDocument();
    expect(screen.getByText('15.230')).toBeInTheDocument();
    // no update permission: no edit button
    expect(screen.queryByRole('button', { name: /Change retention/ })).not.toBeInTheDocument();
  });

  it('saves a longer period with PUT and shows the below-legal-floor problem', async () => {
    const puts: { category: string; body: unknown }[] = [];
    server.use(
      http.get(`${API}/core/me`, () =>
        HttpResponse.json(meWithExtra(P.AUDIT_RETENTION_VIEW, P.AUDIT_RETENTION_UPDATE)),
      ),
      http.get(`${API}/core/audit/retention`, () => HttpResponse.json(policies)),
      http.get(`${API}/core/audit/retention/purges`, () => HttpResponse.json([])),
      http.put(`${API}/core/audit/retention/:category`, async ({ params, request }) => {
        const body = (await request.json()) as { years: number };
        puts.push({ category: params.category as string, body });
        if (body.years < 2) return problem(422, 'below-legal-floor', 'Below the legal floor');
        return HttpResponse.json({ ...policies[0], tenantYears: body.years, effectiveYears: body.years });
      }),
    );
    const user = userEvent.setup();
    renderPage(<AuditRetentionPage />, { path: '/core/audit/retention' });

    await user.click(await screen.findByRole('button', { name: 'Change retention of Security events' }));
    const input = await screen.findByRole('spinbutton', { name: 'Years to keep' });
    await user.clear(input);
    await user.type(input, '1');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('The period is shorter than the legal floor.')).toBeInTheDocument();
    expect(puts).toEqual([{ category: 'SECURITY', body: { years: 1 } }]);

    await user.clear(input);
    await user.type(input, '5');
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(puts).toHaveLength(2));
    expect(puts[1]).toEqual({ category: 'SECURITY', body: { years: 5 } });
  });
});
