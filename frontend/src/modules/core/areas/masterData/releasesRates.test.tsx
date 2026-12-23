import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { CorePermissions as P } from '../../permissions';
import {
  formatRateValue,
  needsAttention,
  type Currency,
  type ExchangeRate,
  type ReleaseNotice,
  type ReleaseNoticeDetail,
} from './api';
import { ReleaseNoticePage, ReleaseNoticesPage } from './ReleaseNoticesPage';
import { ExchangeRatesPage } from './ExchangeRatesPage';

const tenantWide = (code: string) => ({
  code,
  scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
});
const meWithExtra = (...codes: string[]): Me => ({
  ...meFixture,
  permissions: [...meFixture.permissions, ...codes.map(tenantWide)],
});

const notice = (over: Partial<ReleaseNotice> = {}): ReleaseNotice => ({
  releaseNo: 12,
  title: 'Cập nhật ngân hàng 12/2026',
  datasets: ['BANK', 'BANK_BRANCH'],
  effectiveDate: '2026-12-15',
  publishedAt: '2026-12-10T03:00:00Z',
  changeCounts: { ADDED: 2, RETIRED: 1 },
  retiredReferenceCount: 3,
  notifiedAt: '2026-12-10T03:05:00Z',
  acknowledgedAt: null,
  ...over,
});

const detail: ReleaseNoticeDetail = {
  release: notice(),
  changes: [
    { dataset: 'BANK', itemCode: 'OCEANBANK', changeType: 'RETIRED', label: 'Ngân hàng Đại Dương', replacedBy: 'MBV' },
    { dataset: 'BANK', itemCode: 'MBV', changeType: 'ADDED', label: 'Ngân hàng Việt Nam Hiện Đại', replacedBy: null },
  ],
  retiredReferences: [
    {
      module: 'hr',
      entity: 'bank_account',
      recordId: '018f0000-0000-7000-8000-0000000008d1',
      label: 'Nguyễn Văn A – TK lương',
      dataset: 'BANK',
      code: 'OCEANBANK',
      replacedBy: 'MBV',
    },
  ],
};

beforeEach(async () => {
  await changeLanguage('en');
});

describe('release notices', { timeout: 30000 }, () => {
  it('needs attention only when unacknowledged with retired references', () => {
    expect(needsAttention(notice())).toBe(true);
    expect(needsAttention(notice({ acknowledgedAt: '2026-12-11T00:00:00Z' }))).toBe(false);
    expect(needsAttention(notice({ retiredReferenceCount: 0 }))).toBe(false);
    expect(needsAttention(notice({ retiredReferenceCount: null }))).toBe(false);
  });

  it('highlights unacknowledged releases with records on retired values', async () => {
    server.use(
      http.get(`${API}/core/master-data-releases`, () =>
        HttpResponse.json([notice(), notice({ releaseNo: 11, title: 'Tiền tệ', datasets: ['CURRENCY'], retiredReferenceCount: 0, acknowledgedAt: '2026-11-02T00:00:00Z' })]),
      ),
    );
    renderPage(<ReleaseNoticesPage />, { path: '/core/master-data/releases' });

    expect(await screen.findByText(/1 release has records still using retired values/)).toBeInTheDocument();
    const row = screen.getByText('Cập nhật ngân hàng 12/2026').closest('tr')!;
    expect(within(row).getByText('Needs attention')).toBeInTheDocument();
    expect(within(row).getByText('Banks, Bank branches')).toBeInTheDocument();
    expect(within(row).getByText('Retired: 1')).toBeInTheDocument();
    const other = screen.getByText('Tiền tệ').closest('tr')!;
    expect(within(other).getByText('Acknowledged')).toBeInTheDocument();
  });

  it('shows the retired references of a release and acknowledges it', async () => {
    let acknowledged = 0;
    server.use(
      http.get(`${API}/core/master-data-releases/:no`, ({ params }) => {
        expect(params.no).toBe('12');
        return HttpResponse.json(
          acknowledged ? { ...detail, release: notice({ acknowledgedAt: '2026-12-22T01:00:00Z' }) } : detail,
        );
      }),
      http.post(`${API}/core/master-data-releases/:no/acknowledge`, ({ params }) => {
        expect(params.no).toBe('12');
        acknowledged++;
        return HttpResponse.json(notice({ acknowledgedAt: '2026-12-22T01:00:00Z' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReleaseNoticePage releaseNo="12" />, { path: '/core/master-data/releases/12' });

    expect(await screen.findByText('Records using retired values (1)')).toBeInTheDocument();
    expect(screen.getByText('Nguyễn Văn A – TK lương')).toBeInTheDocument();
    expect(screen.getByText(/3 records of this company still use/)).toBeInTheDocument();
    const refRow = screen.getByText('Nguyễn Văn A – TK lương').closest('tr')!;
    expect(within(refRow).getByText('OCEANBANK')).toBeInTheDocument();
    expect(within(refRow).getByText('MBV')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Acknowledge/ }));
    await waitFor(() => expect(acknowledged).toBe(1));
    await waitFor(() => expect(screen.queryByRole('button', { name: /Acknowledge/ })).not.toBeInTheDocument());
  });
});

const currencies: Currency[] = [
  { code: 'VND', nameVi: 'Đồng Việt Nam', nameEn: 'Vietnamese dong', minorUnits: 0 },
  { code: 'USD', nameVi: 'Đô la Mỹ', nameEn: 'US dollar', minorUnits: 2 },
];

const rates: ExchangeRate[] = [
  {
    id: '018f0000-0000-7000-8000-0000000008e1',
    fromCurrency: 'USD',
    toCurrency: 'VND',
    rateType: 'SBV_CENTRAL',
    rateDate: '2026-12-21',
    rate: 25120.5,
    source: 'NHNN',
    note: null,
    tenantRate: false,
    updatedAt: '2026-12-21T02:00:00Z',
  },
  {
    id: '018f0000-0000-7000-8000-0000000008e2',
    fromCurrency: 'USD',
    toCurrency: 'VND',
    rateType: 'BANK_SELL',
    rateDate: '2026-12-21',
    rate: 25480.12345678,
    source: 'VCB',
    note: 'Tỷ giá bán VCB',
    tenantRate: true,
    updatedAt: '2026-12-21T03:00:00Z',
  },
];

describe('exchange rates', { timeout: 30000 }, () => {
  it('formats rates the Vietnamese way with up to 8 decimals', () => {
    expect(formatRateValue(25120.5)).toBe('25.120,5');
    expect(formatRateValue(0.00004123)).toBe('0,00004123');
  });

  it('lists reference and company rates and creates a rate', async () => {
    const created: unknown[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.EXCHANGE_RATE_VIEW, P.EXCHANGE_RATE_UPDATE))),
      http.get(`${API}/core/master-data/currencies`, () => HttpResponse.json(currencies)),
      http.get(`${API}/core/exchange-rates`, ({ request }) => {
        expect(new URL(request.url).searchParams.get('limit')).toBe('200');
        return HttpResponse.json(rates);
      }),
      http.post(`${API}/core/exchange-rates`, async ({ request }) => {
        const body = await request.json();
        created.push(body);
        if (created.length === 1) return problem(409, 'duplicate-rate', 'duplicate');
        return HttpResponse.json({ ...rates[1], id: 'new', rate: 25500 }, { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ExchangeRatesPage />, { path: '/core/master-data/exchange-rates' });

    expect(await screen.findByText('25.120,5')).toBeInTheDocument();
    expect(screen.getByText('25.480,12345678')).toBeInTheDocument();
    // the platform rate is read-only, the company rate can be changed
    const refRow = screen.getByText('25.120,5').closest('tr')!;
    expect(within(refRow).getByText('Reference rate')).toBeInTheDocument();
    expect(within(refRow).queryByRole('button', { name: /Change rate/ })).not.toBeInTheDocument();
    const ownRow = screen.getByText('25.480,12345678').closest('tr')!;
    expect(within(ownRow).getByRole('button', { name: 'Change rate USD/VND of 21/12/2026' })).toBeInTheDocument();
    // the Excel import is pointed out
    expect(screen.getByText(/import type CORE_EXCHANGE_RATE/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Add rate/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'From' }));
    const options = await screen.findAllByTitle('USD', {}, { timeout: 5000 });
    await user.click(options[options.length - 1]!);
    await user.type(within(drawer).getByRole('spinbutton', { name: 'Rate' }), '25500');
    await user.type(within(drawer).getByRole('textbox', { name: 'Source' }), 'VCB');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('A rate for this pair, type and date already exists.')).toBeInTheDocument();
    const first = created[0] as Record<string, unknown>;
    expect(first).toMatchObject({ fromCurrency: 'USD', toCurrency: 'VND', rateType: 'SBV_CENTRAL', rate: 25500, source: 'VCB' });
    expect(first.rateDate).toMatch(/^\d{4}-\d{2}-\d{2}$/);

    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(created).toHaveLength(2));
  });

  it('hides the changes from a user who may only view rates', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.EXCHANGE_RATE_VIEW))),
      http.get(`${API}/core/master-data/currencies`, () => HttpResponse.json(currencies)),
      http.get(`${API}/core/exchange-rates`, () => HttpResponse.json(rates)),
    );
    renderPage(<ExchangeRatesPage />, { path: '/core/master-data/exchange-rates' });
    expect(await screen.findByText('25.480,12345678')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Add rate/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Change rate/ })).not.toBeInTheDocument();
  });

  it('looks up the rate on a date and explains a missing rate', async () => {
    const asked: URLSearchParams[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWithExtra(P.EXCHANGE_RATE_VIEW))),
      http.get(`${API}/core/master-data/currencies`, () => HttpResponse.json(currencies)),
      http.get(`${API}/core/exchange-rates`, () => HttpResponse.json([])),
      http.get(`${API}/core/exchange-rates/as-of`, ({ request }) => {
        const q = new URL(request.url).searchParams;
        asked.push(q);
        if (asked.length === 1)
          return HttpResponse.json({ fromCurrency: 'USD', toCurrency: 'VND', rateType: 'SBV_CENTRAL', rateDate: '2026-12-19', rate: 25100, source: 'NHNN', tenantOverride: false });
        return problem(404, 'no-rate', 'no rate');
      }),
    );
    const user = userEvent.setup();
    renderPage(<ExchangeRatesPage />, { path: '/core/master-data/exchange-rates' });
    await user.click(await screen.findByRole('button', { name: 'Look up' }));
    expect(await screen.findByText('USD/VND: 25.100 (rate of 19/12/2026)')).toBeInTheDocument();
    expect(asked[0]?.get('from')).toBe('USD');
    expect(asked[0]?.get('rateType')).toBe('SBV_CENTRAL');
    await user.click(screen.getByRole('button', { name: 'Look up' }));
    expect(await screen.findByText(/There is no rate for this pair/)).toBeInTheDocument();
  });
});
