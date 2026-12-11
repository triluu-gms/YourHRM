import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { canCommit, canRollback, type ImportJob, type ImportRow, type ImportTypeView } from './api';
import { ImportsPage } from './ImportsPage';
import { ImportJobPage } from './ImportJobPage';
import './i18n';

const JOB = '018f0000-0000-7000-8000-00000000e001';
const OB_JOB = '018f0000-0000-7000-8000-00000000e002';
const LE = '018f0000-0000-7000-8000-00000000e0a1';
const RECON = '018f0000-0000-7000-8000-00000000e0b1';

const empType: ImportTypeView = {
  code: 'PPL_EMPLOYEE_IMPORT',
  ownerModule: 'people',
  nameVi: 'Hồ sơ nhân viên',
  nameEn: 'Employee records',
  templateVersion: '1.2',
  partialCommit: false,
  openingBalance: false,
  dependsOn: [],
  columns: [
    { key: 'employeeCode', headerVi: 'Mã nhân viên', headerEn: 'Employee code', type: 'TEXT', required: true, sensitive: false },
    { key: 'fullName', headerVi: 'Họ và tên', headerEn: 'Full name', type: 'TEXT', required: true, sensitive: false },
  ],
  businessKey: ['employeeCode'],
  controlChecks: [],
};

const balanceType: ImportTypeView = {
  ...empType,
  code: 'PAY_YTD_IMPORT',
  ownerModule: 'payroll',
  nameVi: 'Lũy kế thu nhập đầu kỳ',
  nameEn: 'Opening YTD income',
  openingBalance: true,
  dependsOn: ['PPL_EMPLOYEE_IMPORT'],
  controlChecks: [{ code: 'TOTAL_GROSS', labelVi: 'Tổng thu nhập', labelEn: 'Total gross' }],
};

const job = (over: Partial<ImportJob> = {}): ImportJob => ({
  id: JOB,
  importType: 'PPL_EMPLOYEE_IMPORT',
  ownerModule: 'people',
  mode: 'STANDARD',
  status: 'VALIDATED',
  legalEntityId: LE,
  rowCount: 3,
  errorCount: 0,
  warningCount: 1,
  processedCount: 3,
  createdAt: '2026-12-07T02:00:00Z',
  reconciliation: [],
  ...over,
});

const rows: ImportRow[] = [
  {
    rowNo: 2,
    status: 'ERROR',
    businessKey: 'NV001',
    preview: { employeeCode: 'NV001', fullName: 'Nguyễn Văn A' },
    messages: [{ field: 'fullName', code: 'required', severity: 'ERROR', messageVi: 'Thiếu giá trị', messageEn: 'Missing value' }],
  },
];

beforeEach(async () => {
  await changeLanguage('vi');
  server.use(
    http.get(`${API}/core/imports/types`, () => HttpResponse.json([empType, balanceType])),
    http.get(`${API}/core/legal-entities`, () =>
      HttpResponse.json([{ id: LE, code: 'YC', status: 'ACTIVE', current: { shortName: 'Your Cloud' } }]),
    ),
  );
});

describe('import helpers', () => {
  it('commits a validated standard job only without errors unless partial commit is allowed', () => {
    expect(canCommit(job())).toBe(true);
    expect(canCommit(job({ errorCount: 1 }), empType)).toBe(false);
    expect(canCommit(job({ errorCount: 1 }), { ...empType, partialCommit: true })).toBe(true);
    expect(canCommit(job({ mode: 'OPENING_BALANCE', status: 'VALIDATED' }))).toBe(false);
    expect(canCommit(job({ mode: 'OPENING_BALANCE', status: 'SIGNED_OFF' }))).toBe(true);
  });

  it('rolls back a committed job within its window only', () => {
    const now = new Date('2026-12-07T10:00:00Z');
    expect(canRollback(job({ status: 'COMMITTED', rollbackUntil: '2026-12-08T02:00:00Z' }), now)).toBe(true);
    expect(canRollback(job({ status: 'COMMITTED', rollbackUntil: '2026-12-07T09:00:00Z' }), now)).toBe(false);
    expect(canRollback(job({ status: 'ROLLED_BACK', rollbackUntil: '2026-12-08T02:00:00Z' }), now)).toBe(false);
  });
});

describe('ImportsPage', () => {
  it('lists jobs with type name, status and legal entity, filtered by type', async () => {
    const seen: (string | null)[] = [];
    server.use(
      http.get(`${API}/core/imports/jobs`, ({ request }) => {
        seen.push(new URL(request.url).searchParams.get('importType'));
        return HttpResponse.json([job()]);
      }),
    );
    renderPage(<ImportsPage initialType="PPL_EMPLOYEE_IMPORT" />, { path: '/core/imports' });
    const row = (await screen.findByText('Hồ sơ nhân viên', { selector: 'td' })).closest('tr')!;
    expect(within(row).getByText('Đã kiểm tra')).toBeInTheDocument();
    await waitFor(() => expect(within(row).getByText('YC – Your Cloud')).toBeInTheDocument());
    expect(seen).toContain('PPL_EMPLOYEE_IMPORT');
  });

  it('uploads a file and requires the go-live date for an opening balance', async () => {
    let params: URLSearchParams | undefined;
    let file: FormDataEntryValue | null = null;
    server.use(
      http.get(`${API}/core/imports/jobs`, () => HttpResponse.json([])),
      http.post(`${API}/core/imports/jobs`, async ({ request }) => {
        params = new URL(request.url).searchParams;
        const form = await request.formData();
        file = form.get('file');
        return HttpResponse.json(job({ id: OB_JOB, status: 'UPLOADED', mode: 'OPENING_BALANCE' }), { status: 202 });
      }),
    );
    const user = userEvent.setup();
    const { router } = renderPage(<ImportsPage initialType="PAY_YTD_IMPORT" />, { path: '/core/imports' });
    await user.click(await screen.findByRole('button', { name: /Tải file lên/ }));
    const drawer = await screen.findByRole('dialog');

    await user.click(await within(drawer).findByLabelText('Số dư đầu kỳ'));
    expect(within(drawer).getByText(/Cần ghi trước: Hồ sơ nhân viên/)).toBeInTheDocument();

    await user.click(within(drawer).getByRole('button', { name: /Tải lên và kiểm tra/ }));
    expect(await within(drawer).findByText('Nhập ngày go-live cho số dư đầu kỳ.')).toBeInTheDocument();
    expect(within(drawer).getByText('Chọn file .xlsx hoặc .csv.')).toBeInTheDocument();

    const date = within(drawer).getByLabelText(/Ngày go-live/);
    await user.click(date);
    await user.type(date, '31/12/2026{enter}');
    const input = drawer.querySelector('input[type=file]') as HTMLInputElement;
    await user.upload(input, new File(['x'], 'ytd.xlsx', { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' }));
    await user.click(within(drawer).getByRole('button', { name: /Tải lên và kiểm tra/ }));

    await waitFor(() => expect(params?.get('mode')).toBe('OPENING_BALANCE'));
    expect(params?.get('importType')).toBe('PAY_YTD_IMPORT');
    expect(params?.get('asOfDate')).toBe('2026-12-31');
    expect(file).not.toBeNull(); // jsdom's FormData drops the file name
    await waitFor(() => expect(router.state.location.pathname).toBe(`/core/imports/${OB_JOB}`));
  });
});

describe('ImportsPage templates tab', () => {
  it('lists every import type with its template and downloads it in both languages', async () => {
    const downloads: string[] = [];
    server.use(
      http.get(`${API}/core/imports/jobs`, () => HttpResponse.json([])),
      http.get(`${API}/core/imports/types/:code/template`, ({ params, request }) => {
        downloads.push(`${String(params.code)}:${new URL(request.url).searchParams.get('lang')}`);
        return new HttpResponse(new Blob(['x']), {
          headers: { 'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' },
        });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ImportsPage />, { path: '/core/imports' });
    await user.click(await screen.findByRole('tab', { name: 'File mẫu' }));

    const row = (await screen.findByText('PPL_EMPLOYEE_IMPORT')).closest('tr')!;
    expect(within(row).getByText('Hồ sơ nhân viên')).toBeInTheDocument();
    expect(within(row).getByText('Nhân sự')).toBeInTheDocument();
    expect(within(row).getByText('2 cột (2 bắt buộc)')).toBeInTheDocument();
    const ytd = screen.getByText('PAY_YTD_IMPORT').closest('tr')!;
    expect(within(ytd).getByText('Số dư đầu kỳ')).toBeInTheDocument();

    await user.click(within(row).getByRole('button', { name: 'Tải file mẫu Hồ sơ nhân viên' }));
    await user.click(within(row).getByRole('button', { name: /Mẫu tiếng Anh/ }));
    await waitFor(() => expect(downloads).toEqual(['PPL_EMPLOYEE_IMPORT:vi', 'PPL_EMPLOYEE_IMPORT:en']));

    await user.type(screen.getByLabelText('Tìm loại dữ liệu'), 'lũy kế');
    await waitFor(() => expect(screen.queryByText('PPL_EMPLOYEE_IMPORT')).not.toBeInTheDocument());
    expect(screen.getByText('PAY_YTD_IMPORT')).toBeInTheDocument();
  });

  it('opens the upload drawer on the chosen import type', async () => {
    server.use(http.get(`${API}/core/imports/jobs`, () => HttpResponse.json([])));
    const user = userEvent.setup();
    renderPage(<ImportsPage initialTab="templates" />, { path: '/core/imports' });
    const row = (await screen.findByText('PAY_YTD_IMPORT')).closest('tr')!;
    await user.click(within(row).getByRole('button', { name: /Tải lên/ }));
    const drawer = await screen.findByRole('dialog');
    expect(await within(drawer).findByLabelText('Số dư đầu kỳ')).toBeInTheDocument();
  });
});

describe('ImportJobPage', () => {
  it('shows the dry-run rows with their messages and commits the job', async () => {
    let committed = false;
    server.use(
      http.get(`${API}/core/imports/jobs/${JOB}`, () => HttpResponse.json(job({ status: committed ? 'COMMITTING' : 'VALIDATED' }))),
      http.get(`${API}/core/imports/jobs/${JOB}/rows`, () => HttpResponse.json([{ ...rows[0], status: 'WARNING' }])),
      http.post(`${API}/core/imports/jobs/${JOB}/commit`, () => {
        committed = true;
        return HttpResponse.json(job({ status: 'COMMITTING', processedCount: 0 }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<ImportJobPage jobId={JOB} />, { path: '/core/imports/x' });
    expect(await screen.findByText(/Kiểm tra thử xong/)).toBeInTheDocument();
    expect(await screen.findByText(/Họ và tên: Thiếu giá trị/)).toBeInTheDocument();
    expect(screen.getByText(/Mã nhân viên: NV001/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Tải file lỗi/ })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Ghi dữ liệu/ }));
    await user.click(await screen.findByRole('button', { name: /Xác nhận/ }));
    await waitFor(() => expect(committed).toBe(true));
    expect(await screen.findByText('Đang ghi')).toBeInTheDocument();
  });

  it('blocks the commit while errors remain on an all-or-nothing type', async () => {
    server.use(
      http.get(`${API}/core/imports/jobs/${JOB}`, () => HttpResponse.json(job({ errorCount: 1 }))),
      http.get(`${API}/core/imports/jobs/${JOB}/rows`, () => HttpResponse.json(rows)),
    );
    renderPage(<ImportJobPage jobId={JOB} />, { path: '/core/imports/x' });
    expect(await screen.findByText(/Còn 1 dòng lỗi/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Ghi dữ liệu/ })).not.toBeInTheDocument();
  });

  it('lists the dependants when a rollback is blocked', async () => {
    server.use(
      http.get(`${API}/core/imports/jobs/${JOB}`, () =>
        HttpResponse.json(job({ status: 'COMMITTED', committedAt: '2026-12-07T03:00:00Z', rollbackUntil: '2999-01-01T00:00:00Z' })),
      ),
      http.get(`${API}/core/imports/jobs/${JOB}/rows`, () => HttpResponse.json([])),
      http.post(`${API}/core/imports/jobs/${JOB}/rollback`, () =>
        problem(409, 'rollback-blocked', 'blocked', { blockers: ['NV001: đã có bảng lương 2026-12'] }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<ImportJobPage jobId={JOB} />, { path: '/core/imports/x' });
    await user.click(await screen.findByRole('button', { name: /Hoàn tác/ }));
    await user.click(await screen.findByRole('button', { name: /Xác nhận/ }));
    expect(await screen.findByText(/Không hoàn tác được vì có dữ liệu khác phụ thuộc/)).toBeInTheDocument();
    expect(screen.getByText('NV001: đã có bảng lương 2026-12')).toBeInTheDocument();
  });

  it('waives a reconciliation difference with a reason, then signs off', async () => {
    let current = job({
      id: OB_JOB,
      importType: 'PAY_YTD_IMPORT',
      mode: 'OPENING_BALANCE',
      status: 'RECONCILED',
      asOfDate: '2026-12-31',
      warningCount: 0,
      reconciliation: [
        { id: RECON, checkCode: 'TOTAL_GROSS', grainKey: 'YC', controlValue: 1000, stagedValue: 990, tolerance: 0, status: 'MISMATCH' },
      ],
    });
    let reason: string | undefined;
    let signed = false;
    server.use(
      http.get(`${API}/core/imports/jobs/${OB_JOB}`, () => HttpResponse.json(current)),
      http.get(`${API}/core/imports/jobs/${OB_JOB}/rows`, () => HttpResponse.json([])),
      http.post(`${API}/core/imports/jobs/${OB_JOB}/reconciliation/${RECON}/waive`, async ({ request }) => {
        reason = ((await request.json()) as { reason: string }).reason;
        current = { ...current, reconciliation: [{ ...current.reconciliation[0]!, status: 'WAIVED', waiverReason: reason }] };
        return HttpResponse.json(current);
      }),
      http.post(`${API}/core/imports/jobs/${OB_JOB}/sign-off`, () => {
        signed = true;
        current = { ...current, status: 'SIGNED_OFF', signedOffAt: '2026-12-07T04:00:00Z' };
        return HttpResponse.json(current);
      }),
    );
    const user = userEvent.setup();
    renderPage(<ImportJobPage jobId={OB_JOB} />, { path: '/core/imports/x' });

    expect(await screen.findByText(/1 chênh lệch chưa xử lý/)).toBeInTheDocument();
    expect(screen.getByText('Tổng thu nhập')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Ký xác nhận đối chiếu/ })).toBeDisabled();

    await user.click(screen.getByRole('button', { name: /Chấp nhận chênh lệch/ }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: /Chấp nhận chênh lệch/ }));
    expect(await within(modal).findByText('Nhập lý do chấp nhận chênh lệch.')).toBeInTheDocument();
    await user.type(within(modal).getByLabelText('Lý do'), 'Chênh lệch làm tròn của hệ thống cũ');
    await user.click(within(modal).getByRole('button', { name: /Chấp nhận chênh lệch/ }));
    await waitFor(() => expect(reason).toBe('Chênh lệch làm tròn của hệ thống cũ'));
    expect(await screen.findByText('Đã chấp nhận', { selector: '.ant-tag' })).toBeInTheDocument();

    const signOff = screen.getByRole('button', { name: /Ký xác nhận đối chiếu/ });
    await waitFor(() => expect(signOff).toBeEnabled());
    await user.click(signOff);
    await user.click(await screen.findByRole('button', { name: /Xác nhận/ }));
    await waitFor(() => expect(signed).toBe(true));
    expect(await screen.findByRole('button', { name: /Ghi dữ liệu/ })).toBeInTheDocument();
  });

  it('offers the reconciliation report without control totals and blocks the sign-off while rows have errors', async () => {
    const gradeType: ImportTypeView = {
      ...empType,
      code: 'CORE_GRADE',
      ownerModule: 'core',
      nameVi: 'Ngạch bậc',
      nameEn: 'Grades',
      openingBalance: true,
    };
    const reports: string[] = [];
    server.use(
      http.get(`${API}/core/imports/types`, () => HttpResponse.json([empType, gradeType])),
      http.get(`${API}/core/imports/jobs/${OB_JOB}`, () =>
        HttpResponse.json(
          job({ id: OB_JOB, importType: 'CORE_GRADE', ownerModule: 'core', mode: 'OPENING_BALANCE', status: 'RECONCILED', asOfDate: '2026-07-01', errorCount: 1 }),
        ),
      ),
      http.get(`${API}/core/imports/jobs/${OB_JOB}/rows`, () => HttpResponse.json(rows)),
      http.get(`${API}/core/imports/jobs/${OB_JOB}/reconciliation-report`, ({ request }) => {
        reports.push(new URL(request.url).searchParams.get('lang') ?? '');
        return new HttpResponse(new Blob(['x']), {
          headers: { 'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' },
        });
      }),
    );
    const user = userEvent.setup();
    renderPage(<ImportJobPage jobId={OB_JOB} />, { path: '/core/imports/x' });

    expect(await screen.findByText(/Còn 1 dòng lỗi/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Ký xác nhận đối chiếu/ })).toBeDisabled();
    await user.click(screen.getByRole('button', { name: /Tải báo cáo đối chiếu/ }));
    await waitFor(() => expect(reports).toEqual(['vi']));
  });

  it('hides the actions from a viewer without the run permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith('core.import.view'))),
      http.get(`${API}/core/imports/jobs/${JOB}`, () => HttpResponse.json(job())),
      http.get(`${API}/core/imports/jobs/${JOB}/rows`, () => HttpResponse.json([])),
    );
    renderPage(<ImportJobPage jobId={JOB} />, { path: '/core/imports/x' });
    expect(await screen.findByText(/Kiểm tra thử xong/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Ghi dữ liệu/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Hủy lần nhập/ })).not.toBeInTheDocument();
  });

  it('links a committed punch import to its T&A batch (void) by URL', async () => {
    server.use(
      http.get(`${API}/core/imports/jobs/${JOB}`, () =>
        HttpResponse.json(job({ importType: 'ATT_PUNCH_EXCEL', ownerModule: 'att', status: 'COMMITTED', committedAt: '2026-12-07T03:00:00Z' })),
      ),
      http.get(`${API}/core/imports/jobs/${JOB}/rows`, () => HttpResponse.json([])),
    );
    renderPage(<ImportJobPage jobId={JOB} />, { path: '/core/imports/x' });
    const button = await screen.findByRole('button', { name: /Xem lô chấm công/ });
    expect(button.closest('a')?.getAttribute('href')).toBe(`/attendance/punch-imports?importJobId=${JOB}`);
  });
});
