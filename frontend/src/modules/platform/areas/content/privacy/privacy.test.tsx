import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { TENANT_A, operatorWith, tenantsHandler } from '../shared/testing';
import { parsePeriod, toPeriod, type IncidentView, type PolicyRow } from './api';
import { IncidentsPage } from './IncidentsPage';
import { IncidentDetailPage, transitionsOf } from './IncidentDetailPage';
import { RetentionPoliciesPage } from './RetentionPoliciesPage';

const I1 = '018f0000-0000-7000-8000-00000000f001';
const BASE = `${API}/platform/privacy`;

const incident = (extra: Partial<IncidentView['incident']> = {}, view: Partial<IncidentView> = {}): IncidentView => ({
  incident: {
    id: I1,
    title: 'Leaked export bucket',
    description: 'An export bucket was public for 2 hours',
    severity: 'HIGH',
    status: 'DETECTED',
    personalDataBreach: true,
    dataCategories: ['SALARY'],
    affectedSubjectsEstimate: 120,
    detectedAt: '2026-12-08T02:00:00Z',
    confirmedAt: null,
    containedAt: null,
    closedAt: null,
    tenantNoticeDueAt: null,
    authorityNoticeDueAt: '2026-12-11T02:00:00Z',
    authorityNotifiedAt: null,
    authorityReference: null,
    checklist: { CONTAIN: null, ASSESS_IMPACT: '2026-12-08T03:00:00Z', NOTIFY_TENANTS: null, NOTIFY_AUTHORITY_A05: null, NOTIFY_SUBJECTS_IF_REQUIRED: null, EVIDENCE_PRESERVED: null, POST_INCIDENT_REVIEW: null },
    evidence: [],
    timeline: [{ at: '2026-12-08T02:00:00Z', kind: 'DETECTED', note: 'Incident registered' }],
    reportedBy: null,
    version: 0,
    ...extra,
  },
  tenants: [{ tenantId: TENANT_A, tenantName: 'Công ty An Phát', noticeDueAt: null, notifiedAt: null, noticeChannel: null }],
  countdown: { authorityNoticeDueAt: '2026-12-11T02:00:00Z', authorityHoursLeft: 50, authorityOverdue: false, tenantNoticeDueAt: null, tenantHoursLeft: null },
  ...view,
});

beforeEach(async () => {
  await changeLanguage('en');
});

describe('helpers', () => {
  it('reads and writes ISO periods and offers the legal transitions', () => {
    expect(parsePeriod('P10Y6M')).toEqual({ years: 10, months: 6, days: 0 });
    expect(toPeriod(5, 0)).toBe('P5Y');
    expect(toPeriod(0, 0)).toBeNull();
    expect(transitionsOf(incident())).toEqual(['CONFIRM', 'CONTAIN', 'NOT_A_BREACH', 'AUTHORITY_NOTIFIED']);
    expect(transitionsOf(incident({ status: 'CONTAINED', authorityNotifiedAt: '2026-12-09T00:00:00Z' }))).toEqual(['CLOSE']);
  });
});

describe('IncidentsPage', () => {
  it('lists the incidents with the 72 h clock and reports a new one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${BASE}/incidents`, () =>
        HttpResponse.json([incident(), incident({ id: 'i2', title: 'Old phishing', status: 'CONFIRMED' }, { countdown: { authorityHoursLeft: -5, authorityOverdue: true } })]),
      ),
      http.post(`${BASE}/incidents`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(incident({ id: 'new' }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<IncidentsPage />);
    expect(await screen.findByText('Leaked export bucket')).toBeInTheDocument();
    expect(screen.getByText('50 h left')).toBeInTheDocument();
    expect(screen.getByText('Overdue by 5 h')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /Report an incident/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Title'), 'Lost laptop');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ title: 'Lost laptop', severity: 'HIGH', personalDataBreach: true, tenantIds: [], detectedAt: null }));
  });

  it('hides reporting from an operator who is not the security officer', async () => {
    server.use(operatorWith(R.PLATFORM_OPS), http.get(`${BASE}/incidents`, () => HttpResponse.json([incident()])));
    renderPage(<IncidentsPage />);
    expect(await screen.findByText('Leaked export bucket')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Report an incident/ })).not.toBeInTheDocument();
  });
});

describe('IncidentDetailPage', () => {
  it('confirms, ticks the checklist, records the tenant notice and the A05 notice', async () => {
    const calls: { path: string; body: unknown }[] = [];
    let current = incident();
    const record = (path: string, next: () => IncidentView) =>
      http.post(`${BASE}/incidents/${I1}/${path}`, async ({ request }) => {
        calls.push({ path, body: await request.json() });
        current = next();
        return HttpResponse.json(current);
      });
    server.use(
      operatorWith(R.SECURITY_OFFICER),
      tenantsHandler,
      http.get(`${BASE}/incidents/${I1}`, () => HttpResponse.json(current)),
      http.get(`${BASE}/incidents/${I1}/templates`, () => HttpResponse.json({ tenantNoticeVi: 'Kính gửi quý khách', tenantNoticeEn: 'Dear customer', authorityNoticeVi: 'Kính gửi A05' })),
      record('transitions', () =>
        calls.at(-1)?.body && (calls.at(-1)?.body as { action: string }).action === 'AUTHORITY_NOTIFIED'
          ? incident({ status: 'CONFIRMED', confirmedAt: '2026-12-08T04:00:00Z', authorityNotifiedAt: '2026-12-09T00:00:00Z', authorityReference: 'A05-77' })
          : incident({ status: 'CONFIRMED', confirmedAt: '2026-12-08T04:00:00Z' }),
      ),
      record('checklist', () => incident({ status: 'CONFIRMED', confirmedAt: '2026-12-08T04:00:00Z', checklist: { ...current.incident.checklist, CONTAIN: '2026-12-08T05:00:00Z' } })),
      record('notifications', () => ({
        ...incident({ status: 'CONFIRMED', confirmedAt: '2026-12-08T04:00:00Z' }),
        tenants: [{ tenantId: TENANT_A, tenantName: 'Công ty An Phát', noticeDueAt: null, notifiedAt: '2026-12-08T06:00:00Z', noticeChannel: 'PHONE' }],
      })),
    );
    const user = userEvent.setup();
    renderPage(<IncidentDetailPage incidentId={I1} />);
    expect(await screen.findByText('Incident registered')).toBeInTheDocument();

    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    let modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calls[0]).toEqual({ path: 'transitions', body: { action: 'CONFIRM', note: null, authorityReference: null } }));
    expect(await screen.findByText('Confirmed', { selector: '.ant-tag' })).toBeInTheDocument();

    await user.click(screen.getByRole('checkbox', { name: 'Contain' }));
    await waitFor(() => expect(calls[1]).toEqual({ path: 'checklist', body: { reference: 'CONTAIN' } }));

    await user.click(screen.getByRole('tab', { name: 'Tenants (1)' }));
    await user.click(await screen.findByRole('combobox', { name: 'Channel' }));
    await user.click(await screen.findByTitle('Phone'));
    await user.click(screen.getByRole('button', { name: 'Record the notice' }));
    await waitFor(() => expect(calls[2]).toEqual({ path: 'notifications', body: { tenantId: TENANT_A, channel: 'PHONE' } }));
    expect(await screen.findByText(/Phone$/)).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Record the A05 notice' }));
    modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Authority reference'), 'A05-77');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(calls[3]?.body).toEqual({ action: 'AUTHORITY_NOTIFIED', note: null, authorityReference: 'A05-77' }));

    await user.click(screen.getByRole('tab', { name: 'Notice templates' }));
    expect(await screen.findByText('Kính gửi A05')).toBeInTheDocument();
  });

  it('is read-only for an operator without the security role', async () => {
    server.use(operatorWith(R.PLATFORM_OPS), tenantsHandler, http.get(`${BASE}/incidents/${I1}`, () => HttpResponse.json(incident())));
    renderPage(<IncidentDetailPage incidentId={I1} />);
    expect(await screen.findByText('Incident registered')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Confirm' })).not.toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Contain' })).toBeDisabled();
  });
});

const policy = (extra: Partial<PolicyRow> = {}): PolicyRow => ({
  dataCategory: 'PAYROLL_RECORD',
  retentionPeriod: 'P10Y',
  legalFloor: 'P10Y',
  anchorEvent: 'RECORD_DATE',
  action: 'ARCHIVE',
  global: true,
  ...extra,
});

describe('RetentionPoliciesPage', () => {
  it('lists the policies and changes a period', async () => {
    let put: { category: string; body: unknown } | undefined;
    server.use(
      operatorWith(R.LEGAL_PUBLISHER),
      http.get(`${BASE}/retention-policies`, () => HttpResponse.json([policy(), policy({ dataCategory: 'CANDIDATE', retentionPeriod: 'P1Y6M', legalFloor: null, anchorEvent: 'LAST_ACTIVITY', action: 'ANONYMISE' })])),
      http.put(`${BASE}/retention-policies/:category`, async ({ params, request }) => {
        put = { category: String(params.category), body: await request.json() };
        return HttpResponse.json(policy({ retentionPeriod: 'P12Y' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<RetentionPoliciesPage />);
    expect(await screen.findByText('1 year 6 months')).toBeInTheDocument();
    expect(screen.getAllByText('10 years')).toHaveLength(2);
    await user.click((await screen.findAllByRole('button', { name: 'Edit' }))[0] as HTMLElement);
    const drawer = await screen.findByRole('dialog');
    const years = within(drawer).getByLabelText('Retention (years)');
    await user.clear(years);
    await user.type(years, '12');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(put).toEqual({ category: 'PAYROLL_RECORD', body: { retentionPeriod: 'P12Y', legalFloor: 'P10Y', anchorEvent: 'RECORD_DATE', action: 'ARCHIVE' } }));
  });

  it('switches a category to applied with the decision as reason (BR-SAAS-082)', async () => {
    let sent: unknown;
    server.use(
      operatorWith(R.LEGAL_PUBLISHER),
      http.get(`${BASE}/retention-policies`, () => HttpResponse.json([policy({ applyEnabled: false })])),
      http.put(`${BASE}/retention-policies/:category/apply`, async ({ params, request }) => {
        sent = { category: String(params.category), ...((await request.json()) as object) };
        return HttpResponse.json(policy({ applyEnabled: true }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<RetentionPoliciesPage />);
    expect(await screen.findByText('Counts only')).toBeInTheDocument();
    await user.click(screen.getByRole('switch', { name: 'Retention job applies PAYROLL_RECORD' }));
    const modal = await screen.findByRole('dialog', { name: 'Let the retention job apply PAYROLL_RECORD' });
    expect(within(modal).getByText(/cannot be undone/)).toBeInTheDocument();
    await user.type(within(modal).getByRole('textbox'), 'PO + DPO 2027-01');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(sent).toEqual({ category: 'PAYROLL_RECORD', enabled: true, reason: 'PO + DPO 2027-01' }));
  });

  it('hides editing from an operator who cannot publish', async () => {
    server.use(operatorWith(R.LEGAL_AUTHOR), http.get(`${BASE}/retention-policies`, () => HttpResponse.json([policy()])));
    renderPage(<RetentionPoliciesPage />);
    expect(await screen.findByText('PAYROLL_RECORD')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    expect(screen.queryByRole('switch')).not.toBeInTheDocument();
  });
});
