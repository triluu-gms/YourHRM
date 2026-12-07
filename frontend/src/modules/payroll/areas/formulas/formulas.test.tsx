import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Formula, FormulaCatalogue, FormulaVersion, LookupTable, LookupVersion } from './api';
import { FormulasPage } from './FormulasPage';
import { FormulaDetailPage } from './FormulaDetailPage';
import { LookupTablesPage } from './LookupTablesPage';
import { LookupTableDetailPage } from './LookupTableDetailPage';

const F1 = '018f0000-0000-7000-8000-0000000002a1';
const FV1 = '018f0000-0000-7000-8000-0000000002b1';
const FV2 = '018f0000-0000-7000-8000-0000000002b2';
const T1 = '018f0000-0000-7000-8000-0000000002c1';
const TV1 = '018f0000-0000-7000-8000-0000000002d1';

const formula: Formula = { id: F1, code: 'BASIC_PRORATED', name: 'Lương cơ bản theo công', resultType: 'DECIMAL', status: 'ACTIVE', version: 1 };

const published: FormulaVersion = {
  id: FV1,
  formulaId: F1,
  versionNo: 1,
  validFrom: '2026-01-01',
  validTo: null,
  expression: 'ELEMENT("BASE_SALARY") * ATT("WORKED_DAYS") / ATT("STD_DAYS")',
  expressionSha256: 'a'.repeat(64),
  languageVersion: '1.0',
  dependencies: ['BASE_SALARY', 'WORKED_DAYS'],
  status: 'PUBLISHED',
  publishedAt: '2026-01-02T03:00:00Z',
  version: 2,
  diagnostics: [],
  usedBy: [{ runId: 'r1', runNo: 'RUN-202611-1', status: 'APPROVED', periodFrom: '2026-11-01', periodTo: '2026-12-01' }],
};

const draft: FormulaVersion = { ...published, id: FV2, versionNo: 2, validFrom: '2027-01-01', status: 'DRAFT', publishedAt: null, version: 1, usedBy: [] };

const catalogue: FormulaCatalogue = {
  languageVersion: '1.0',
  asOf: '2026-11-01',
  bareCodes: false,
  functions: [{ name: 'ROUND', signature: 'ROUND(number, digits)', descriptionVi: 'Làm tròn', descriptionEn: 'Rounds a number' }],
  components: [{ code: 'BASE_SALARY', nameVi: 'Lương cơ bản', nameEn: 'Base salary', type: 'EARNING', status: 'ACTIVE' }],
  params: [],
  attendance: ['WORKED_DAYS'],
  employeeAttributes: [],
  ytd: [],
  tables: [],
};

describe('FormulasPage', () => {
  it('lists the formulas and creates one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/payroll/formulas`, () => HttpResponse.json([formula])),
      http.post(`${API}/payroll/formulas`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...formula, id: 'new' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<FormulasPage />);
    expect(await screen.findByText('BASIC_PRORATED')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /New formula/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'ot_pay');
    await user.type(within(drawer).getByLabelText('Name'), 'Tiền làm thêm giờ');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toEqual({ code: 'OT_PAY', name: 'Tiền làm thêm giờ', resultType: 'DECIMAL', status: null, version: null }));
  });
});

describe('FormulaDetailPage', () => {
  const handlers = (versions: FormulaVersion[]) => [
    http.get(`${API}/payroll/formulas/${F1}`, () => HttpResponse.json({ formula, versions })),
    http.get(`${API}/payroll/formulas/catalogue`, () => HttpResponse.json(catalogue)),
  ];

  it('publishes a draft, ending the open-ended version', async () => {
    let body: unknown;
    server.use(
      ...handlers([published, draft]),
      http.post(`${API}/payroll/formulas/${F1}/versions/${FV2}/publish`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ published: { ...draft, status: 'PUBLISHED' }, ended: published });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<FormulaDetailPage formulaId={F1} />);
    expect(await screen.findByText('RUN-202611-1 · Approved')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Publish' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Publish' }));
    await waitFor(() => expect(body).toEqual({ version: 1, closeOpenEnded: true }));
  });

  it('disables publishing a draft that does not compile', async () => {
    const broken: FormulaVersion = {
      ...draft,
      diagnostics: [{ code: 'unknown-name', category: 'NAME', line: 1, column: 9, length: 4, messageVi: 'Tên không tồn tại', messageEn: 'Unknown name' }],
    };
    server.use(...handlers([broken]));
    await changeLanguage('en');
    renderPage(<FormulaDetailPage formulaId={F1} />);
    expect(await screen.findByRole('button', { name: 'Publish' })).toBeDisabled();
  });

  it('checks a new version against the catalogue and inserts a catalogue entry', async () => {
    let checked: Record<string, unknown> | undefined;
    server.use(
      ...handlers([published]),
      http.post(`${API}/payroll/formulas/validate`, async ({ request }) => {
        checked = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({
          ok: false,
          dependencies: [],
          errors: [{ code: 'unknown-name', category: 'NAME', line: 1, column: 1, length: 3, messageVi: 'Tên không tồn tại', messageEn: 'Unknown name FOO' }],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<FormulaDetailPage formulaId={F1} />);
    await user.click(await screen.findByRole('button', { name: /New version/ }));
    const drawer = await screen.findByRole('dialog');
    const text = within(drawer).getByLabelText(/Formula \(result/);
    await user.type(text, 'FOO + ');
    await user.click(await within(drawer).findByRole('button', { name: 'ROUND(number, digits)' }));
    expect(text).toHaveValue('FOO + ROUND(');
    await user.click(within(drawer).getByRole('button', { name: 'Check' }));
    expect(await within(drawer).findByText('Unknown name FOO')).toBeInTheDocument();
    expect(checked).toMatchObject({ expression: 'FOO + ROUND(', resultType: 'DECIMAL' });
  });
});

describe('Lookup tables', () => {
  const table: LookupTable = {
    id: T1,
    code: 'REGION_MIN',
    nameVi: 'Lương tối thiểu vùng',
    kind: 'KEYED',
    keyTypes: ['INTEGER'],
    valueType: 'DECIMAL',
    referenceKind: 'TABLE',
    status: 'ACTIVE',
    version: 0,
  };
  const version: LookupVersion = {
    id: TV1,
    tableId: T1,
    versionNo: 1,
    validFrom: '2026-01-01',
    status: 'PUBLISHED',
    rowCount: 1,
    version: 1,
    rows: [{ rowNo: 1, keys: ['1'], value: 4960000 }],
    usedBy: [],
  };

  it('hides the create action without the formula update permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.FORMULA_VIEW))),
      http.get(`${API}/payroll/lookup-tables`, () => HttpResponse.json([table])),
    );
    await changeLanguage('en');
    renderPage(<LookupTablesPage />);
    expect(await screen.findByText('REGION_MIN')).toBeInTheDocument();
    expect(screen.getByText('Integer → Decimal')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New table/ })).not.toBeInTheDocument();
  });

  it('copies a published version into a new draft with its rows', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/payroll/lookup-tables/${T1}`, () => HttpResponse.json({ table, versions: [version] })),
      http.post(`${API}/payroll/lookup-tables/${T1}/versions`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...version, id: 'v2', versionNo: 2, status: 'DRAFT' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LookupTableDetailPage tableId={T1} />);
    expect(await screen.findByText('LOOKUP("REGION_MIN", k1)')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Copy' }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByLabelText('Value')).toHaveValue('4960000');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body?.rows).toEqual([{ keys: ['1'], value: '4960000' }]));
  });
});
