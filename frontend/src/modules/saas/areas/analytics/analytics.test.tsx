import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { DashboardView, DatasetForm, DesignView, HrMetricsView, Rendered, RenderedWidget } from './api';
import { AnalyticsPage } from './AnalyticsPage';

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));

const summary = { code: 'core.users', module: 'core', nameVi: 'Người dùng', nameEn: 'Users' };
const form: DatasetForm = {
  report: summary,
  columns: [
    { key: 'status', labelVi: 'Trạng thái', labelEn: 'Status', type: 'TEXT', sensitivity: 'NONE' },
    { key: 'email', labelVi: 'Email', labelEn: 'E-mail', type: 'TEXT', sensitivity: 'PII' },
  ],
};
const rendered: Rendered = {
  columns: ['COUNT'],
  rows: [[42]],
  truncated: false,
  datasetTruncated: true,
  maskLevel: 'FULL',
  computedAt: '2026-12-16T02:00:00Z',
};
const design: DesignView = {
  id: '018f0000-0000-7000-8000-00000000a001',
  name: 'Users by status',
  datasetCode: 'core.users',
  visualization: 'BAR',
  spec: { dimensions: ['status'], measures: [{ aggregate: 'COUNT' }], filters: [] },
  visibility: 'TENANT',
  mine: true,
  updatedAt: '2026-12-16T02:00:00Z',
};
const dashboard: DashboardView = {
  id: '018f0000-0000-7000-8000-00000000d001',
  name: 'HR board',
  audienceRoles: ['HR_HEAD'],
  audiencePermissions: ['saas.analytics.view'],
  widgets: [{ designId: design.id }, { designId: '018f0000-0000-7000-8000-00000000a002' }],
  mine: true,
  updatedAt: '2026-12-16T02:00:00Z',
};
const widgets: RenderedWidget[] = [
  {
    widget: { designId: design.id },
    designName: 'Users by status',
    visualization: 'BAR',
    result: { ...rendered, columns: ['status', 'COUNT'], rows: [['ACTIVE', 40], ['LOCKED', 2]], datasetTruncated: false },
  },
  { widget: { designId: '018f0000-0000-7000-8000-00000000a002' }, error: 'unknown-design' },
];
const metrics: HrMetricsView = {
  from: '2026-11',
  to: '2026-12',
  months: [
    { month: '2026-11', headcount: 10, hires: 2, leavers: 1, turnoverPercent: 10.53 },
    { month: '2026-12', headcount: 11, hires: 1, leavers: 0, turnoverPercent: 0 },
  ],
  truncated: false,
};

beforeEach(async () => {
  server.use(
    http.get(`${API}/saas/analytics/datasets`, () => HttpResponse.json([{ module: 'core', reports: [summary] }])),
    http.get(`${API}/saas/analytics/datasets/core.users`, () => HttpResponse.json(form)),
    http.get(`${API}/saas/analytics/designs`, () => HttpResponse.json([design])),
    http.get(`${API}/saas/analytics/dashboards`, () => HttpResponse.json([dashboard])),
    http.get(`${API}/saas/analytics/dashboards/${dashboard.id}/render`, () => HttpResponse.json(widgets)),
    http.get(`${API}/saas/analytics/hr-metrics`, () => HttpResponse.json(metrics)),
    http.get(`${API}/saas/analytics/dashboards/audience-roles`, () =>
      HttpResponse.json([{ code: 'CEO', nameVi: 'Tổng giám đốc', nameEn: 'Chief executive' }, { code: 'HR_HEAD', nameVi: 'HR_HEAD', nameEn: 'HR_HEAD' }]),
    ),
  );
  await changeLanguage('en');
});

describe('AnalyticsPage', () => {
  it('previews a design on the first dataset and saves it shared with the company', async () => {
    server.use(asMe(meSaas(P.REPORT_DESIGN_CREATE)));
    let previewed: unknown = null;
    let saved: unknown = null;
    server.use(
      http.post(`${API}/saas/analytics/designs/preview`, async ({ request }) => {
        previewed = await request.json();
        return HttpResponse.json(rendered);
      }),
      http.post(`${API}/saas/analytics/designs`, async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json(design);
      }),
    );
    const user = userEvent.setup();
    renderPage(<AnalyticsPage />);
    expect(await screen.findByRole('tab', { name: 'Report designer' })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Dashboards' })).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('button', { name: 'Preview' })).toBeEnabled());
    await user.click(screen.getByRole('button', { name: 'Preview' }));
    expect(await screen.findByText('42')).toBeInTheDocument();
    expect(screen.getByText(/The dataset was cut at the row limit/)).toBeInTheDocument();
    expect(previewed).toEqual({
      datasetCode: 'core.users',
      spec: { dimensions: [], measures: [{ aggregate: 'COUNT', column: null }], filters: [] },
    });

    await user.type(screen.getByLabelText('Name'), 'Headcount total');
    await user.click(screen.getByRole('switch', { name: 'Share with the company' }));
    await user.click(screen.getByRole('button', { name: 'Save design' }));
    await waitFor(() => expect(saved).toMatchObject({ name: 'Headcount total', datasetCode: 'core.users', visibility: 'TENANT', visualization: 'TABLE' }));
  });

  it('shows a dashboard with its bars and the widget that cannot be shown', async () => {
    server.use(asMe(meSaas(P.DASHBOARD_VIEW)));
    const user = userEvent.setup();
    renderPage(<AnalyticsPage />);
    expect(await screen.findByText('HR board')).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: 'Report designer' })).not.toBeInTheDocument();
    expect(screen.queryByText('New dashboard')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Open' }));
    const bars = await screen.findByRole('list', { name: 'Bar chart' });
    expect(within(bars).getAllByRole('listitem')).toHaveLength(2);
    expect(within(bars).getByText('ACTIVE')).toBeInTheDocument();
    expect(screen.getByText('This widget cannot be shown (unknown-design).')).toBeInTheDocument();
  });

  it('shares a new dashboard with a Core role by default, permissions only when asked', async () => {
    server.use(asMe(meSaas(P.DASHBOARD_VIEW, P.DASHBOARD_UPDATE, P.REPORT_DESIGN_CREATE)));
    let sent: unknown = null;
    server.use(
      http.post(`${API}/saas/analytics/dashboards`, async ({ request }) => {
        sent = await request.json();
        return HttpResponse.json(dashboard);
      }),
    );
    const user = userEvent.setup();
    renderPage(<AnalyticsPage />);
    expect(await screen.findByText('New dashboard')).toBeInTheDocument();
    expect(screen.queryByLabelText('Also shown to holders of these permissions')).not.toBeInTheDocument();
    await user.type(screen.getByLabelText('Dashboard name'), 'CEO board');
    await user.click(screen.getByLabelText('Shown to these roles'));
    await user.click(await screen.findByText('Chief executive (CEO)'));
    await user.click(screen.getByLabelText('Designs'));
    await user.click(await screen.findByText('Users by status', { selector: '.ant-select-item-option-content' }));
    await user.click(screen.getByRole('button', { name: 'Save design' }));
    await waitFor(() =>
      expect(sent).toEqual({ name: 'CEO board', audienceRoles: ['CEO'], audiencePermissions: [], widgets: [{ designId: design.id }] }),
    );
    await user.click(screen.getByRole('switch', { name: /Also share by permission/ }));
    expect(screen.getByLabelText('Also shown to holders of these permissions')).toBeInTheDocument();
  });

  it('lists monthly headcount, hires, leavers and turnover', async () => {
    server.use(asMe(meSaas(P.ANALYTICS_VIEW)));
    renderPage(<AnalyticsPage />);
    expect(await screen.findByText('2026-11')).toBeInTheDocument();
    const row = screen.getByText('2026-11').closest('tr') as HTMLElement;
    expect(within(row).getByText('10.53')).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Turnover (%)' })).toBeInTheDocument();
  });

  it('runs a saved design from the list', async () => {
    server.use(
      asMe(meSaas(P.REPORT_DESIGN_CREATE)),
      http.post(`${API}/saas/analytics/designs/${design.id}/run`, () =>
        HttpResponse.json({ ...rendered, columns: ['status', 'COUNT'], rows: [['ACTIVE', 7]], datasetTruncated: false }),
      ),
    );
    const user = userEvent.setup();
    renderPage(<AnalyticsPage />);
    expect(await screen.findByText('Users by status')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Run' }));
    const bars = await screen.findByRole('list', { name: 'Bar chart' });
    expect(within(bars).getByText('7')).toBeInTheDocument();
  });
});
