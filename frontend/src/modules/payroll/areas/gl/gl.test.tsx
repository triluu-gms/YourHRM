import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { GlMapping, JournalDetail } from './api';
import { GlMappingsPage } from './GlMappingsPage';
import { GlJournalsPage } from './GlJournalsPage';

const LE = '018f0000-0000-7000-8000-0000000009a1';
const M1 = '018f0000-0000-7000-8000-0000000009b1';
const R1 = '018f0000-0000-7000-8000-0000000009c1';
const J1 = '018f0000-0000-7000-8000-0000000009d1';

const mapping: GlMapping = {
  id: M1,
  legalEntityId: null,
  componentCode: 'BASE_SALARY',
  costCategory: 'ADMIN',
  chartOfAccounts: 'TT200',
  debitAccount: '642',
  creditAccount: '334',
  segmentRules: { cost_centre: 'DEBIT' },
  validFrom: '2026-01-01',
  validTo: null,
  version: 2,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/payroll/components`, () =>
    HttpResponse.json([{ id: 'c1', code: 'BASE_SALARY', nameVi: 'Lương cơ bản', nameEn: 'Base salary', type: 'EARNING', status: 'ACTIVE' }]),
  ),
];

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('GlMappingsPage', () => {
  it('lists the mappings and creates one for every legal entity', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/gl-mappings`, () => HttpResponse.json([mapping])),
      http.post(`${API}/payroll/gl-mappings`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...mapping, id: 'new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GlMappingsPage />);
    expect(await screen.findByText('BASE_SALARY')).toBeInTheDocument();
    expect(screen.getByText('All legal entities')).toBeInTheDocument();
    expect(screen.getByText('Administration (642)')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New mapping/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Pay component'));
    await pickOption('BASE_SALARY – Base salary', user);
    await user.type(within(drawer).getByLabelText('Debit account'), '622');
    await user.type(within(drawer).getByLabelText('Credit account'), '334');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        legalEntityId: null,
        componentCode: 'BASE_SALARY',
        costCategory: 'ANY',
        chartOfAccounts: 'TT200',
        debitAccount: '622',
        creditAccount: '334',
        segmentRules: { cost_centre: 'DEBIT', org_unit: 'NONE' },
        validTo: null,
        version: null,
      }),
    );
  });

  it('refuses the same debit and credit account', async () => {
    server.use(...lookups, http.get(`${API}/payroll/gl-mappings`, () => HttpResponse.json([mapping])));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GlMappingsPage />);
    await user.click(await screen.findByRole('button', { name: 'Edit' }));
    const drawer = await screen.findByRole('dialog');
    const credit = within(drawer).getByLabelText('Credit account');
    await user.clear(credit);
    await user.type(credit, '642');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('The debit and credit accounts must differ')).toBeInTheDocument();
  });

  it('lists the unmapped components of a legal entity', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/gl-mappings`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/gl-mappings/unmapped`, () => HttpResponse.json([{ componentCode: 'MEAL', componentType: 'ALLOWANCE', system: false }])),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GlMappingsPage />);
    await user.click(await screen.findByRole('tab', { name: 'Unmapped components' }));
    expect(await screen.findByText(/Pick a legal entity/)).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Legal entity' }));
    await pickOption('LE01 – Cty A', user);
    expect(await screen.findByText('MEAL')).toBeInTheDocument();
  });

  it('hides the changes from a viewer', async () => {
    server.use(...lookups, http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.GL_VIEW))), http.get(`${API}/payroll/gl-mappings`, () => HttpResponse.json([mapping])));
    await changeLanguage('en');
    renderPage(<GlMappingsPage />);
    expect(await screen.findByText('BASE_SALARY')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New mapping/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
  });
});

describe('GlJournalsPage', () => {
  it('generates the journal of the run and shows its balanced lines', async () => {
    let body: unknown;
    const detail: JournalDetail = {
      journal: {
        id: J1,
        runId: R1,
        legalEntityId: LE,
        journalNo: 'GL-2026-11-001',
        postingDate: '2026-11-30',
        periodMonth: '2026-11-01',
        status: 'GENERATED',
        totalDebit: 20000000,
        totalCredit: 20000000,
        createdAt: '2026-12-04T03:00:00Z',
        version: 0,
      },
      lines: [
        { lineNo: 1, accountCode: '642', debit: 20000000, credit: 0, componentCode: 'BASE_SALARY', description: 'BASE_SALARY' },
        { lineNo: 2, accountCode: '334', debit: 0, credit: 20000000, componentCode: 'HI_EE', description: 'HI_EE' },
      ],
    };
    let journals: JournalDetail['journal'][] = [];
    server.use(
      http.get(`${API}/payroll/runs`, () =>
        HttpResponse.json([{ id: R1, runNo: 'PR-2026-11-001', payGroupId: 'g', legalEntityId: LE, periodMonth: '2026-11-01', runType: 'REGULAR', status: 'PAID' }]),
      ),
      http.get(`${API}/payroll/runs/${R1}/gl-journals`, () => HttpResponse.json(journals)),
      http.post(`${API}/payroll/runs/${R1}/gl-journals`, async ({ request }) => {
        body = await request.json();
        journals = [detail.journal];
        return HttpResponse.json(detail, { status: 201 });
      }),
      http.get(`${API}/payroll/gl-journals/${J1}`, () => HttpResponse.json(detail)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<GlJournalsPage />);
    await user.click(await screen.findByRole('button', { name: /Generate journal/ }));
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
    await user.click(within(modal).getByRole('button', { name: /Generate journal/ }));
    await waitFor(() => expect(body).toEqual({ postingDate: '2026-11-30' }));
    expect(await screen.findByText('Balanced')).toBeInTheDocument();
    // FE-BUG-019 (GL): component and description show names, not the codes stored by the builder
    expect(screen.getAllByText('Health insurance (employee)').length).toBe(2);
    expect(screen.queryByText('HI_EE')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Export CSV/ })).toBeInTheDocument();
  });
});
