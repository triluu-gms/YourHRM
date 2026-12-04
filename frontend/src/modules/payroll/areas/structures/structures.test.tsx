import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { PayScale, ScaleStep, Structure } from './api';
import { StructuresPage } from './StructuresPage';
import { StructureDetailPage } from './StructureDetailPage';
import { PayScaleDetailPage } from './PayScaleDetailPage';

const LE = '018f0000-0000-7000-8000-0000000004a1';
const S1 = '018f0000-0000-7000-8000-0000000004b1';
const C1 = '018f0000-0000-7000-8000-0000000004c1';
const GS = '018f0000-0000-7000-8000-0000000004d1';
const G1 = '018f0000-0000-7000-8000-0000000004d2';
const SC = '018f0000-0000-7000-8000-0000000004e1';

const structure: Structure = {
  id: S1,
  code: 'OFFICE',
  name: 'Khối văn phòng',
  criteria: { legalEntityId: LE, gradeId: G1, employeeCategoryCode: null, workerCategoryCode: null, contractTypeCode: null, payGroupId: null },
  priority: 100,
  validFrom: '2026-01-01',
  validTo: null,
  status: 'DRAFT',
  version: 2,
  lines: [],
};

const line = { id: 'l1', componentId: C1, componentCode: 'BASE', componentName: 'Lương cơ bản', defaultAmount: 10000000, formulaId: null, calcOrder: 10, mandatory: true };

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', shortName: 'Cty A' } }])),
  http.get(`${API}/core/grade-structures`, () => HttpResponse.json([{ id: GS, code: 'GS', name: 'Ngạch', version: 1 }])),
  http.get(`${API}/core/grade-structures/${GS}/grades`, () =>
    HttpResponse.json([{ id: G1, gradeStructureId: GS, code: 'G3', name: 'Chuyên viên', rankOrder: 3, active: true, validFrom: '2020-01-01', validTo: null, version: 1 }]),
  ),
  http.get(`${API}/core/employee-categories`, () => HttpResponse.json([])),
  http.get(`${API}/payroll/pay-groups`, () => HttpResponse.json([])),
  http.get(`${API}/payroll/formulas`, () => HttpResponse.json([])),
  http.get(`${API}/payroll/components`, () => HttpResponse.json([{ id: C1, code: 'BASE', nameVi: 'Lương cơ bản', type: 'EARNING', status: 'ACTIVE' }])),
];

describe('StructuresPage', () => {
  it('lists the structures with their criteria and creates one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/salary-structures`, () => HttpResponse.json([structure])),
      http.post(`${API}/payroll/salary-structures`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...structure, id: 'new', code: 'FACTORY' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<StructuresPage />);
    expect(await screen.findByText('OFFICE')).toBeInTheDocument();
    expect(await screen.findByText(/G3 – Chuyên viên/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New structure/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Code'), 'factory');
    await user.type(within(drawer).getByLabelText('Name'), 'Khối nhà máy');
    await user.type(within(drawer).getByLabelText('Contract type'), 'hdld');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({
        code: 'FACTORY',
        name: 'Khối nhà máy',
        priority: 100,
        validTo: null,
        criteria: { legalEntityId: null, gradeId: null, contractTypeCode: 'HDLD', workerCategoryCode: null },
        version: null,
      }),
    );
  });

  it('hides the create action without the update permission', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.COMPENSATION_VIEW))),
      http.get(`${API}/payroll/salary-structures`, () => HttpResponse.json([structure])),
    );
    await changeLanguage('en');
    renderPage(<StructuresPage />);
    expect(await screen.findByText('OFFICE')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New structure/ })).not.toBeInTheDocument();
  });
});

describe('StructureDetailPage', () => {
  it('cannot activate a structure without lines', async () => {
    server.use(...lookups, http.get(`${API}/payroll/salary-structures/${S1}`, () => HttpResponse.json(structure)));
    await changeLanguage('en');
    renderPage(<StructureDetailPage structureId={S1} />);
    expect(await screen.findByText(/No lines yet/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Activate' })).toBeDisabled();
  });

  it('shows the lines and activates the structure', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/salary-structures/${S1}`, () => HttpResponse.json({ ...structure, lines: [line] })),
      http.post(`${API}/payroll/salary-structures/${S1}/status`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...structure, lines: [line], status: 'ACTIVE', version: 3 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<StructureDetailPage structureId={S1} />);
    expect(await screen.findByText('BASE')).toBeInTheDocument();
    expect(screen.getByText(/10[.,]000[.,]000/)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Activate' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ status: 'ACTIVE', version: 2 }));
  });
});

describe('PayScaleDetailPage', () => {
  const scale: PayScale = {
    id: SC,
    code: 'NN',
    name: 'Thang lương nhà nước',
    legalEntityId: null,
    scaleType: 'COEFFICIENT',
    baseParamKey: 'BASE_SALARY',
    baseAmount: null,
    registeredRef: null,
    status: 'ACTIVE',
    version: 1,
  };
  const step: ScaleStep = { id: 's1', payScaleId: SC, gradeId: null, stepCode: 'B1', stepNo: 1, amount: null, coefficient: 2.34, monthsToNextStep: 36, validFrom: '2024-07-01', validTo: null, version: 1 };

  it('shows coefficient steps and adds the next step', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      ...lookups,
      http.get(`${API}/payroll/pay-scales/${SC}`, () => HttpResponse.json(scale)),
      http.get(`${API}/payroll/pay-scales/${SC}/steps`, () => HttpResponse.json([step])),
      http.post(`${API}/payroll/pay-scales/${SC}/steps`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...step, id: 's2', stepNo: 2, stepCode: 'B2' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PayScaleDetailPage scaleId={SC} />);
    expect(await screen.findByText('2.34')).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Coefficient' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Add step/ }));
    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByLabelText('Step code')).toHaveValue('B2');
    await user.type(within(drawer).getByLabelText('Coefficient'), '2.67');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ stepCode: 'B2', stepNo: 2, coefficient: 2.67, amount: null, closePrevious: true }));
  });
});
