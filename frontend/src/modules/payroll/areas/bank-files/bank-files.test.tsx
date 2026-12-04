import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { BankFile, BankFileTemplate } from './api';
import { TemplatesPage } from './TemplatesPage';
import { BankFilesPage } from './BankFilesPage';

const R1 = '018f0000-0000-7000-8000-0000000008a1';
const T1 = '018f0000-0000-7000-8000-0000000008b1';
const T2 = '018f0000-0000-7000-8000-0000000008b2';
const F1 = '018f0000-0000-7000-8000-0000000008c1';
const LE = '018f0000-0000-7000-8000-0000000008d1';

const tpl: BankFileTemplate = {
  id: T1,
  code: 'VCB_CSV',
  bankCode: 'VCB',
  name: 'Vietcombank CSV',
  templateVersion: 2,
  fileFormat: 'CSV',
  transferScope: 'BOTH',
  encoding: 'UTF-8',
  layout: { detail: [{ name: 'Account', source: 'ACCOUNT_NO' }] },
  status: 'ACTIVE',
  global: false,
  version: 3,
};

const platform: BankFileTemplate = { ...tpl, id: T2, code: 'BIDV_XLSX', bankCode: 'BIDV', name: 'BIDV Excel', templateVersion: 1, fileFormat: 'XLSX', global: true };

const file: BankFile = {
  id: F1,
  runId: R1,
  legalEntityId: LE,
  payerBankAccountId: 'acc1',
  payerAccountMasked: '••••6789',
  templateId: T1,
  templateCode: 'VCB_CSV',
  templateVersion: 2,
  fileSeq: 1,
  transferScope: 'BOTH',
  paymentDate: '2026-12-05',
  lineCount: 12,
  totalAmount: 198000000,
  status: 'GENERATED',
  generationCount: 1,
  createdAt: '2026-12-04T03:00:00Z',
  version: 0,
};

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(`.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`);
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

describe('TemplatesPage', () => {
  it('lists the templates and creates one with the sample layout', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/payroll/bank-file-templates`, () => HttpResponse.json([tpl, platform])),
      http.post(`${API}/payroll/bank-file-templates`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...tpl, id: 'new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TemplatesPage />);
    expect(await screen.findByText('VCB_CSV')).toBeInTheDocument();
    expect(screen.getByText('Platform')).toBeInTheDocument();
    // a platform template offers the sample only
    expect(screen.getAllByRole('button', { name: /New version/ })).toHaveLength(1);

    await user.click(screen.getByRole('button', { name: /New template/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'acb_csv');
    await user.type(within(drawer).getByLabelText('Bank code'), 'acb');
    await user.type(within(drawer).getByLabelText('Name'), 'ACB CSV');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ code: 'ACB_CSV', bankCode: 'ACB', name: 'ACB CSV', fileFormat: 'CSV', transferScope: 'BOTH', encoding: 'UTF-8' }));
    expect((body?.layout as { detail: unknown[] }).detail.length).toBeGreaterThan(0);
  });

  it('refuses a layout that is not JSON', async () => {
    server.use(http.get(`${API}/payroll/bank-file-templates`, () => HttpResponse.json([tpl])));
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TemplatesPage />);
    await user.click(await screen.findByRole('button', { name: /New version/ }));
    const drawer = await screen.findByRole('dialog');
    const layout = within(drawer).getByLabelText('Layout');
    await user.clear(layout);
    await user.type(layout, 'not json');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await within(drawer).findByText('The layout is not valid JSON')).toBeInTheDocument();
  });

  it('hides the changes without the update permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.BANKFILE_VIEW))),
      http.get(`${API}/payroll/bank-file-templates`, () => HttpResponse.json([tpl])),
    );
    await changeLanguage('en');
    renderPage(<TemplatesPage />);
    expect(await screen.findByText('VCB_CSV')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New template/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Deactivate/ })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Sample file/ })).toBeInTheDocument();
  });
});

describe('BankFilesPage', () => {
  const base = [
    http.get(`${API}/payroll/runs`, () =>
      HttpResponse.json([{ id: R1, runNo: 'PR-2026-11-001', payGroupId: 'g', legalEntityId: LE, periodMonth: '2026-11-01', runType: 'REGULAR', status: 'APPROVED', paymentDate: '2026-12-05' }]),
    ),
    http.get(`${API}/payroll/bank-file-templates`, () => HttpResponse.json([tpl])),
    http.get(`${API}/core/legal-entities/${LE}/bank-accounts`, () => HttpResponse.json([])),
  ];

  it('generates the files of the run and reports the employees without an account', async () => {
    let body: unknown;
    let files: BankFile[] = [];
    server.use(
      ...base,
      http.get(`${API}/payroll/runs/${R1}/bank-files`, () => HttpResponse.json(files)),
      http.post(`${API}/payroll/runs/${R1}/bank-files`, async ({ request }) => {
        body = await request.json();
        files = [file];
        return HttpResponse.json(
          { runId: R1, generation: 1, files: [file], missing: [{ employmentId: 'e9', employeeNo: 'NV009', fullName: 'Trần Thị B', net: 5000000, reason: 'NO_ACCOUNT' }], skipped: 1 },
          { status: 201 },
        );
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<BankFilesPage />);
    expect(await screen.findByText(/No payment file for this run yet/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Generate files/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Template'));
    await pickOption('VCB_CSV v2 · VCB · All transfers', user);
    await user.click(within(drawer).getByRole('button', { name: 'Generate' }));
    await waitFor(() => expect(body).toEqual({ templateId: T1, interbankTemplateId: null, payerBankAccountId: null, paymentDate: '2026-12-05' }));
    expect(await screen.findByText(/1 employees could not be paid by transfer/)).toBeInTheDocument();
    expect(screen.getByText('No salary account')).toBeInTheDocument();
    expect(await screen.findByText('••••6789')).toBeInTheDocument();
  });

  it('marks a generated file as sent', async () => {
    let sent: unknown;
    server.use(
      ...base,
      http.get(`${API}/payroll/runs/${R1}/bank-files`, () => HttpResponse.json([file])),
      http.post(`${API}/payroll/bank-files/${F1}/sent`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json({ ...file, status: 'SENT' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<BankFilesPage />);
    await user.click(await screen.findByRole('button', { name: 'Mark as sent' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(sent).toEqual({ version: 0 }));
  });

  it('shows the generation refusal in the drawer', async () => {
    server.use(
      ...base,
      http.get(`${API}/payroll/runs/${R1}/bank-files`, () => HttpResponse.json([])),
      http.post(`${API}/payroll/runs/${R1}/bank-files`, () => problem(422, 'payer-account-required')),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<BankFilesPage />);
    await user.click(await screen.findByRole('button', { name: /Generate files/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByLabelText('Template'));
    await pickOption('VCB_CSV v2 · VCB · All transfers', user);
    await user.click(within(drawer).getByRole('button', { name: 'Generate' }));
    expect(await within(drawer).findByText(/Pick a payer account/)).toBeInTheDocument();
  });

  it('does not offer to mark sent without the pay permission', async () => {
    server.use(
      ...base,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.BANKFILE_GENERATE))),
      http.get(`${API}/payroll/runs/${R1}/bank-files`, () => HttpResponse.json([file])),
    );
    await changeLanguage('en');
    renderPage(<BankFilesPage />);
    expect(await screen.findByText('••••6789')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Mark as sent' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Download/ })).toBeInTheDocument();
  });
});
