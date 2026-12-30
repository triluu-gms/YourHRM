import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import type { Me } from '@/shared/auth';
import { changeLanguage } from '@/shared/i18n';
import { ListExportButton } from '@/shared/components';
import { SaasPermissions as P } from '../../permissions';
import type { FileView, ModuleReports, OutputKind, Preview, ReportForm, StatutoryTemplate } from './api';
import { ReportCataloguePage } from './ReportCataloguePage';
import { ReportPage } from './ReportPage';
import { StatutoryTemplatesPage } from './StatutoryTemplatesPage';
import { OutputFilesPage } from './OutputFilesPage';
import { reauthenticate } from './common';

vi.mock('./common', async (importOriginal) => ({ ...(await importOriginal<Record<string, unknown>>()), reauthenticate: vi.fn() }));

const LE = '018f0000-0000-7000-8000-0000000009a1';
const F1 = '018f0000-0000-7000-8000-0000000009f1';
const F2 = '018f0000-0000-7000-8000-0000000009f2';

/** The tenant owner fixture with exactly these SaaS permission codes (the shared fixture holds none). */
const meWithSaas = (...codes: string[]): Me => ({
  ...meFixture,
  permissions: [
    ...meFixture.permissions,
    ...codes.map((code) => ({ code, scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }] })),
  ],
});
const ALL = Object.values(P);
const asMe = (...codes: string[]) => http.get(`${API}/core/me`, () => HttpResponse.json(meWithSaas(...codes)));
const lookups = http.get(`${API}/core/legal-entities`, () =>
  HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', shortName: 'Cty A' } }]),
);
const file = (body = 'x', name = 'file.xlsx') =>
  new HttpResponse(body, { headers: { 'Content-Type': 'application/octet-stream', 'Content-Disposition': `attachment; filename="${name}"` } });

beforeEach(async () => {
  await changeLanguage('en');
  URL.createObjectURL = vi.fn(() => 'blob:x');
  URL.revokeObjectURL = vi.fn();
});
afterEach(() => vi.clearAllMocks());

// ------------------------------------------------------------------------------------------------ catalogue

const catalogue: ModuleReports[] = [
  { module: 'hr', reports: [{ code: 'hr.employee_roster', module: 'hr', kind: 'REPORT', nameVi: 'Danh sách lao động tại ngày', nameEn: 'Employee roster', category: 'HEADCOUNT', dataSource: 'OLTP' }] },
  { module: 'core', reports: [{ code: 'core.audit_log', module: 'core', kind: 'REPORT', nameVi: 'Nhật ký kiểm toán', nameEn: 'Audit log', category: 'AUDIT', dataSource: 'OLTP' }] },
];

describe('ReportCataloguePage', () => {
  it('lists the reports by module and filters by module on the server', async () => {
    const asked: (string | null)[] = [];
    server.use(
      asMe(...ALL),
      http.get(`${API}/saas/reports`, ({ request }) => {
        const m = new URL(request.url).searchParams.get('module');
        asked.push(m);
        return HttpResponse.json(m ? catalogue.filter((x) => x.module === m) : catalogue);
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportCataloguePage />);
    expect(await screen.findByRole('link', { name: 'Employee roster' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Audit log' })).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Module' }));
    await user.click(await screen.findByText('Core (1)'));
    await waitFor(() => expect(screen.queryByRole('link', { name: 'Employee roster' })).not.toBeInTheDocument());
    expect(asked).toContain('core');
  });
});

// ------------------------------------------------------------------------------------------------ one report

const form: ReportForm = {
  report: catalogue[0]!.reports[0]!,
  parameters: [
    { name: 'asOf', type: 'DATE', required: true, labelVi: 'Tại ngày', labelEn: 'As of', options: [], defaultValue: '2026-11-30' },
    { name: 'status', type: 'ENUM', required: false, labelVi: 'Trạng thái', labelEn: 'Status', options: ['ACTIVE', 'TERMINATED'], defaultValue: null },
    { name: 'security', type: 'BOOLEAN', required: false, labelVi: 'Bảo mật', labelEn: 'Security only', options: [] },
  ],
  columns: [
    { key: 'employeeNo', labelVi: 'Mã', labelEn: 'Employee number', type: 'TEXT', sensitivity: 'NONE' },
    { key: 'birthDate', labelVi: 'Ngày sinh', labelEn: 'Date of birth', type: 'DATE', sensitivity: 'PII' },
  ],
  canExport: true,
};

const preview: Preview = {
  code: 'hr.employee_roster',
  asOf: '2026-11-30',
  dataAsOf: '2026-12-09T03:00:00Z',
  columns: form.columns,
  rows: [
    ['NV001', '••••'],
    ['NV002', '••••'],
  ],
  truncated: true,
  maskLevel: 'PII',
};

describe('ReportPage', () => {
  it('builds the form from the typed parameters, previews with masks and indicators, and exports', async () => {
    let previewBody: Record<string, unknown> | undefined;
    let exportBody: Record<string, unknown> | undefined;
    server.use(
      asMe(...ALL),
      lookups,
      http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)),
      http.post(`${API}/saas/reports/hr.employee_roster/preview`, async ({ request }) => {
        previewBody = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(preview);
      }),
      http.post(`${API}/saas/reports/hr.employee_roster/export`, async ({ request }) => {
        exportBody = (await request.json()) as Record<string, unknown>;
        return file('pdf', 'roster.pdf');
      }),
    );
    const user = userEvent.setup();
    renderPage(<ReportPage code="hr.employee_roster" />);
    expect(await screen.findByLabelText('As of')).toHaveValue('30/11/2026');
    expect(screen.getByRole('combobox', { name: 'Status' })).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Security only' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Preview/ }));
    expect(await screen.findByText('NV001')).toBeInTheDocument();
    expect(previewBody).toMatchObject({ parameters: { asOf: '2026-11-30' }, limit: 200 });
    expect(screen.getAllByText('••••')).toHaveLength(2);
    expect(screen.getByText(/Only the first 2 rows are shown/)).toBeInTheDocument();
    expect(screen.getByText(/Data as of 09\/12\/2026/)).toBeInTheDocument();
    expect(screen.getByText('Effective on 30/11/2026')).toBeInTheDocument();
    expect(screen.getByText('Personal data masked')).toBeInTheDocument();

    await user.click(screen.getByRole('radio', { name: 'PDF (.pdf)' }));
    await user.click(screen.getByRole('button', { name: /Export file/ }));
    await waitFor(() => expect(exportBody).toMatchObject({ parameters: { asOf: '2026-11-30' }, format: 'pdf', lang: 'en', columns: [] }));
  });

  it('explains 422 export-too-large with the limit', async () => {
    server.use(
      asMe(...ALL),
      lookups,
      http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)),
      http.post(`${API}/saas/reports/hr.employee_roster/export`, () => problem(422, 'export-too-large', 'too many', { limit: 50000 })),
    );
    const user = userEvent.setup();
    renderPage(<ReportPage code="hr.employee_roster" />);
    await user.click(await screen.findByRole('button', { name: /Export file/ }));
    expect(await screen.findByText('The result has more than 50000 rows and cannot be exported.')).toBeInTheDocument();
    expect(screen.getByText(/Narrow the parameters/)).toBeInTheDocument();
  });

  it('hides the export without saas.report.export', async () => {
    server.use(asMe(P.REPORT_VIEW), lookups, http.get(`${API}/saas/reports/hr.employee_roster`, () => HttpResponse.json(form)));
    renderPage(<ReportPage code="hr.employee_roster" />);
    expect(await screen.findByRole('button', { name: /Preview/ })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Export file/ })).not.toBeInTheDocument();
  });
});

// ------------------------------------------------------------------------------------------------ list export

describe('ListExportButton', () => {
  it('posts the filters and visible columns with the format and language', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      asMe(...ALL),
      http.post(`${API}/saas/exports/lists/hr.employees`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return file('csv', 'employees.csv');
      }),
    );
    const user = userEvent.setup();
    renderPage(<ListExportButton listCode="hr.employees" filters={{ q: 'an', status: 'ACTIVE', legalEntityId: undefined }} columns={['employeeNo', 'fullName']} />);
    await user.click(await screen.findByRole('button', { name: /Export list/ }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('radio', { name: 'CSV (.csv)' }));
    await user.click(within(dialog).getByRole('radio', { name: 'Vietnamese' }));
    await user.click(within(dialog).getByRole('button', { name: /Export/ }));
    expect(await within(dialog).findByText('Exported employees.csv')).toBeInTheDocument();
    expect(body).toEqual({ parameters: { q: 'an', status: 'ACTIVE' }, columns: ['employeeNo', 'fullName'], format: 'csv', lang: 'vi' });
  });

  it('queues the same export in the background and points to My exports (BR-SAAS-053)', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      asMe(...ALL),
      http.post(`${API}/saas/report-exports/lists/hr.employees`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ id: '018f0000-0000-7000-8000-0000000000e1', status: 'REQUESTED' }, { status: 202 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ListExportButton listCode="hr.employees" filters={{ q: 'an' }} columns={['fullName']} />);
    await user.click(await screen.findByRole('button', { name: /Export list/ }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Run in background' }));
    expect(await within(dialog).findByText(/runs in the background/)).toBeInTheDocument();
    expect(within(dialog).getByRole('link', { name: 'Open My exports' })).toHaveAttribute('href', '/saas/report-exports');
    expect(body).toEqual({ parameters: { q: 'an' }, columns: ['fullName'], format: 'xlsx', lang: 'en' });
  });

  it('shows 422 export-too-large in the dialog and is hidden without the permission', async () => {
    server.use(asMe(...ALL), http.post(`${API}/saas/exports/lists/hr.employees`, () => problem(422, 'export-too-large', 'x', { limit: 50000 })));
    const user = userEvent.setup();
    const { unmount } = renderPage(<ListExportButton listCode="hr.employees" filters={{}} />);
    await user.click(await screen.findByRole('button', { name: /Export list/ }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: /Export/ }));
    expect(await within(dialog).findByText(/exceeds the number of rows/)).toBeInTheDocument();
    unmount();

    server.use(asMe(P.REPORT_VIEW));
    renderPage(
      <div>
        ready
        <ListExportButton listCode="hr.employees" filters={{}} />
      </div>,
    );
    expect(await screen.findByText('ready')).toBeInTheDocument();
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByRole('button', { name: /Export list/ })).not.toBeInTheDocument();
  });
});

// ------------------------------------------------------------------------------------------------ templates

const template: StatutoryTemplate = {
  id: '018f0000-0000-7000-8000-0000000009e1',
  formCode: '05_KK',
  version: '2.1',
  ownerModule: 'pay',
  titleVi: 'Tờ khai 05/KK-TNCN',
  titleEn: 'PIT return 05/KK',
  outputFormat: 'XML',
  validFrom: '2026-01-01',
  validTo: null,
  fields: [{ key: 'mst', labelVi: 'Mã số thuế', labelEn: 'Tax code', section: 'HEADER', type: 'TEXT', required: true, maxLength: 14, target: '/HSoThueDTu/MST' }],
  hasXsd: true,
  contentSha256: 'abcdef0123456789abcdef',
};

describe('StatutoryTemplatesPage', () => {
  it('shows the version in force for the period and lists every XML error by line and column', async () => {
    let period: string | null = null;
    let sent = '';
    server.use(
      asMe(...ALL),
      http.get(`${API}/saas/statutory-templates`, () => HttpResponse.json([template])),
      http.get(`${API}/saas/statutory-templates/05_KK/in-force`, ({ request }) => {
        period = new URL(request.url).searchParams.get('period');
        return HttpResponse.json(template);
      }),
      http.post(`${API}/saas/statutory-templates/05_KK/validate`, async ({ request }) => {
        sent = await request.text();
        return HttpResponse.json({
          checked: true,
          formCode: '05_KK',
          version: '2.1',
          problems: [
            { field: 'MST', line: 3, column: 17, message: 'Invalid tax code' },
            { field: 'KyKKhai', line: 9, column: 4, message: 'Missing element' },
          ],
        });
      }),
    );
    const user = userEvent.setup();
    renderPage(<StatutoryTemplatesPage />);
    expect(await screen.findByText('PIT return 05/KK')).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Form' }));
    await user.click(await screen.findByText('05_KK · PIT return 05/KK'));
    expect(await screen.findByText('Tax code')).toBeInTheDocument();
    expect(period).toMatch(/^\d{4}-\d{2}-01$/);

    const input = document.querySelector('input[type=file]') as HTMLInputElement;
    await user.upload(input, new File(['<xml/>'], '05kk.xml', { type: 'application/xml' }));
    await user.click(screen.getByRole('button', { name: /Check/ }));
    expect(await screen.findByText(/The file has 2 errors against version 2.1/)).toBeInTheDocument();
    expect(screen.getByText('Invalid tax code')).toBeInTheDocument();
    expect(screen.getByText('17')).toBeInTheDocument();
    expect(screen.getByText('Missing element')).toBeInTheDocument();
    expect(sent).toBe('<xml/>');
  });

  it('says when no version is in force', async () => {
    server.use(
      asMe(...ALL),
      http.get(`${API}/saas/statutory-templates`, () => HttpResponse.json([template])),
      http.get(`${API}/saas/statutory-templates/05_KK/in-force`, () => problem(404, 'not-found', 'none')),
    );
    const user = userEvent.setup();
    renderPage(<StatutoryTemplatesPage />);
    await user.click(await screen.findByRole('combobox', { name: 'Form' }));
    await user.click(await screen.findByText('05_KK · PIT return 05/KK'));
    expect(await screen.findByText('No published version is in force for this period.')).toBeInTheDocument();
  });
});

// ------------------------------------------------------------------------------------------------ output files

const bankKind: OutputKind = { code: 'BANK_PAYMENT_FILE', module: 'pay', nameVi: 'File chi lương ngân hàng', nameEn: 'Bank payment file', category: 'BANK', stepUp: true, uploadTarget: 'BANK', formCode: null };
const kkKind: OutputKind = { code: 'PIT_05KK_XML', module: 'pay', nameVi: 'Tờ khai 05/KK-TNCN (XML)', nameEn: 'PIT return 05/KK (XML)', category: 'TAX', stepUp: false, uploadTarget: 'ETAX', formCode: '05_KK' };
const files: FileView[] = [
  {
    kind: bankKind,
    file: { kind: bankKind.code, id: F1, legalEntityId: LE, title: 'Lương 11/2026', period: '2026-11-30', status: 'GENERATED', generatedAt: '2026-11-29T03:00:00Z', rowCount: 120, reference: 'BF-0001' },
    downloads: 0,
    history: [],
  },
  {
    kind: kkKind,
    file: { kind: kkKind.code, id: F2, legalEntityId: LE, title: '05/KK 11/2026', period: '2026-11-01', status: 'GENERATED', generatedAt: '2026-12-01T03:00:00Z', reference: '11/2026' },
    downloads: 1,
    lastDownloadedAt: '2026-12-02T03:00:00Z',
    history: [{ action: 'DOWNLOADED', at: '2026-12-02T03:00:00Z', fileName: '05kk.xml', sha256: 'aaaabbbbccccdddd', templateVersion: '2.1', stepUp: false }],
  },
];
const outputHandlers = [
  lookups,
  http.get(`${API}/saas/output-files/kinds`, () => HttpResponse.json([bankKind, kkKind])),
  http.get(`${API}/saas/output-files`, () => HttpResponse.json(files)),
];
const rowOf = (text: string) => screen.getByText(text).closest('tr') as HTMLElement;

describe('OutputFilesPage', () => {
  it('lists the files, sends the user to re-authenticate on step-up-required and shows statutory XML errors', async () => {
    server.use(
      asMe(...ALL),
      ...outputHandlers,
      http.get(`${API}/saas/output-files/BANK_PAYMENT_FILE/${F1}/content`, () => problem(403, 'step-up-required', 'step up')),
      http.get(`${API}/saas/output-files/PIT_05KK_XML/${F2}/content`, () =>
        problem(422, 'statutory-xml-invalid', 'bad', { formCode: '05_KK', version: '2.1', problems: [{ field: 'MST', line: 3, column: 17, message: 'Invalid tax code' }] }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<OutputFilesPage />);
    expect(await screen.findByText('Lương 11/2026')).toBeInTheDocument();
    expect(screen.getByText('Step-up required')).toBeInTheDocument();

    await user.click(within(rowOf('Lương 11/2026')).getByRole('button', { name: /Download/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/Downloading a Bank payment file needs a session/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Sign in again' }));
    expect(reauthenticate).toHaveBeenCalled();
    await user.click(within(dialog).getByRole('button', { name: /Cancel/ }));

    await user.click(within(rowOf('05/KK 11/2026')).getByRole('button', { name: /Download/ }));
    expect(await screen.findByText('The 05_KK XML does not match the published template')).toBeInTheDocument();
    expect(screen.getByText('Invalid tax code')).toBeInTheDocument();
  });

  it('marks a file as sent and shows its history', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      asMe(...ALL),
      ...outputHandlers,
      http.post(`${API}/saas/output-files/BANK_PAYMENT_FILE/${F1}/uploaded`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...files[0], uploadedOn: '2026-12-09', uploadReference: 'VCB-123' });
      }),
    );
    const user = userEvent.setup();
    renderPage(<OutputFilesPage />);
    await user.click(within(await screen.findByText('Lương 11/2026').then((e) => e.closest('tr') as HTMLElement)).getByRole('button', { name: /Mark as sent to the bank/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Bank batch reference'), 'VCB-123');
    await user.click(within(dialog).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toMatchObject({ reference: 'VCB-123' }));
    expect(body?.uploadedOn).toMatch(/^\d{4}-\d{2}-\d{2}$/);

    await user.click(within(rowOf('05/KK 11/2026')).getByRole('button', { name: 'History' }));
    expect(await screen.findByText('Checked against template version 2.1')).toBeInTheDocument();
    expect(screen.getByText('05kk.xml')).toBeInTheDocument();
  });

  it('hides the upload mark without saas.output_file.update', async () => {
    server.use(asMe(P.OUTPUT_FILE_VIEW), ...outputHandlers);
    renderPage(<OutputFilesPage />);
    expect(await screen.findByText('Lương 11/2026')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: /Download/ }).length).toBe(2);
    expect(screen.queryByRole('button', { name: /Mark as/ })).not.toBeInTheDocument();
  });
});
