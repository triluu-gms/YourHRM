import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { JobReport, NightlyReport } from './api';
import { JobReportsPage } from './JobReportsPage';
import { JobReportDetailPage } from './JobReportDetailPage';

const LE = '018f0000-0000-7000-8000-0000000000a1';
const RPT = '018f0000-0000-7000-8000-0000000000b1';
const RUN = '018f0000-0000-7000-8000-0000000000c1';

const steps: JobReport['steps'] = [
  {
    step: 'HOLD_RECONCILIATION',
    count: 1,
    incidents: [
      {
        code: 'ATT_HOLD_MISSING',
        runId: RUN,
        runNo: 'RUN-202701-REGULAR-1',
        runStatus: 'SUBMITTED',
        attPeriodId: LE,
        employmentId: null,
        resultVersion: 1,
        detail: 'T&A has no ACTIVE hold on the period',
      },
    ],
    items: [],
    failures: [],
  },
  {
    step: 'RESULT_ARCHIVE',
    count: 4,
    incidents: [],
    items: [{ beforeMonth: '2023-12-01', runs: 2, employees: 4 }],
    failures: [],
  },
  {
    step: 'RETENTION_REVIEW',
    count: 1,
    incidents: [],
    items: [
      {
        code: 'RETENTION_ENDED',
        legalEntityId: LE,
        category: 'PAYROLL_RESULT',
        paramKey: 'RETENTION.PAYROLL_RECORD_YEARS',
        years: 5,
        anchoredBefore: '2021-12-04',
        records: 1,
        oldestAnchor: '2021-05-31',
      },
      {
        code: 'RETENTION_UNRESOLVED',
        legalEntityId: LE,
        category: 'SI_RECORD',
        paramKey: 'RETENTION.SI_RECORD_YEARS',
      },
    ],
    failures: [],
  },
];

const report: JobReport = {
  id: RPT,
  jobCode: 'NIGHTLY',
  runOn: '2026-12-04',
  triggerType: 'SCHEDULED',
  outcome: 'INCIDENTS',
  incidentCount: 1,
  steps,
  startedAt: '2026-12-03T19:30:00Z',
  finishedAt: '2026-12-03T19:30:05Z',
  createdBy: null,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () =>
    HttpResponse.json([
      { id: LE, code: 'LE01', current: { legalNameVi: 'Công ty A', legalNameEn: 'Company A' } },
    ]),
  ),
];

describe('JobReportsPage', () => {
  it('lists the reports and runs the job now for a holder of pay.job.run', async () => {
    let ran = 0;
    const limits: (string | null)[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.JOB_VIEW, P.JOB_RUN))),
      http.get(`${API}/payroll/jobs/reports`, ({ request }) => {
        limits.push(new URL(request.url).searchParams.get('limit'));
        return HttpResponse.json([
          report,
          {
            ...report,
            id: '018f0000-0000-7000-8000-0000000000b2',
            runOn: '2026-12-03',
            outcome: 'OK',
            incidentCount: 0,
          },
        ]);
      }),
      http.post(`${API}/payroll/jobs/nightly/run`, () => {
        ran++;
        const r: NightlyReport = {
          id: RPT,
          runOn: '2026-12-04',
          trigger: 'MANUAL',
          outcome: 'OK',
          incidentCount: 0,
          steps,
        };
        return HttpResponse.json(r);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<JobReportsPage />);
    expect(await screen.findByText('04/12/2026')).toBeInTheDocument();
    expect(screen.getByText('Incidents', { selector: '.ant-tag' })).toBeInTheDocument();
    expect(screen.getByText('OK', { selector: '.ant-tag' })).toBeInTheDocument();
    expect(screen.getAllByText('Scheduled')).toHaveLength(2);
    expect(limits).toContain('30');

    await user.click(screen.getByRole('button', { name: 'Run now' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(ran).toBe(1));
  });

  it('switches to the payslip publication reports, without a manual run', async () => {
    const jobs: (string | null)[] = [];
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.JOB_VIEW, P.JOB_RUN))),
      http.get(`${API}/payroll/jobs/reports`, ({ request }) => {
        jobs.push(new URL(request.url).searchParams.get('job'));
        return HttpResponse.json([]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<JobReportsPage />);
    expect(await screen.findByRole('button', { name: 'Run now' })).toBeInTheDocument();
    expect(jobs).toEqual(['NIGHTLY']);

    await user.click(screen.getByRole('combobox', { name: 'Job' }));
    const option = await waitFor(() => {
      const el = document.querySelector(
        '.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="Payslip publication (hourly)"]',
      );
      expect(el).not.toBeNull();
      return el as HTMLElement;
    });
    await user.click(option);
    await waitFor(() => expect(jobs).toContain('PAYSLIP_PUBLISH'));
    expect(await screen.findByText(/No report yet for this job/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Run now' })).not.toBeInTheDocument();
  });

  it('hides the manual run without pay.job.run and shows the empty hint', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.JOB_VIEW))),
      http.get(`${API}/payroll/jobs/reports`, () => HttpResponse.json([])),
    );
    await changeLanguage('vi');
    renderPage(<JobReportsPage />);
    expect(await screen.findByText(/Chưa có lần chạy nào/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Chạy ngay' })).not.toBeInTheDocument();
  });

  it('shows the problem when the scope is not tenant-wide', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.JOB_VIEW))),
      http.get(`${API}/payroll/jobs/reports`, () => problem(403, 'tenant-scope-required')),
    );
    await changeLanguage('en');
    renderPage(<JobReportsPage />);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });
});

describe('JobReportDetailPage', () => {
  it('shows each step: the drifts, the archiving and the retention review', async () => {
    server.use(
      ...lookups,
      http.get(`${API}/payroll/jobs/reports/${RPT}`, () => HttpResponse.json(report)),
    );
    await changeLanguage('en');
    renderPage(<JobReportDetailPage reportId={RPT} />);
    expect(await screen.findByText('Payroll job report of 04/12/2026')).toBeInTheDocument();
    expect(
      screen.getByText(/1 drift between payroll runs and attendance periods needs attention/),
    ).toBeInTheDocument();

    const holds = screen.getByTestId('step-HOLD_RECONCILIATION');
    expect(
      within(holds).getByText('Time & Attendance no longer holds the period for the run awaiting approval'),
    ).toBeInTheDocument();
    expect(within(holds).getByText('RUN-202701-REGULAR-1')).toBeInTheDocument();

    const archive = screen.getByTestId('step-RESULT_ARCHIVE');
    expect(within(archive).getByText('12/2023')).toBeInTheDocument();
    expect(within(archive).getByText('4')).toBeInTheDocument();

    const retention = screen.getByTestId('step-RETENTION_REVIEW');
    expect(await within(retention).findAllByText('LE01 – Company A')).toHaveLength(2);
    expect(within(retention).getByText('Period ended')).toBeInTheDocument();
    expect(within(retention).getByText('No period (kept)')).toBeInTheDocument();
    expect(within(retention).getByText('31/05/2021')).toBeInTheDocument();
  });

  it('shows the errors of a failed step', async () => {
    const failed: JobReport = {
      ...report,
      outcome: 'FAILED',
      incidentCount: 0,
      steps: [
        {
          step: 'HOLD_RECONCILIATION',
          count: 0,
          incidents: [],
          items: [],
          failures: ['BadSqlGrammarException: boom'],
        },
      ],
    };
    server.use(http.get(`${API}/payroll/jobs/reports/${RPT}`, () => HttpResponse.json(failed)));
    await changeLanguage('vi');
    renderPage(<JobReportDetailPage reportId={RPT} />);
    expect(await screen.findByText(/Có bước bị lỗi/)).toBeInTheDocument();
    expect(screen.getByText('BadSqlGrammarException: boom')).toBeInTheDocument();
  });
});
