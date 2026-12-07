import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { RetroCase } from './api';
import { RetroPage } from './RetroPage';

const LE = '018f0000-0000-7000-8000-000000000ba1';
const C1 = '018f0000-0000-7000-8000-000000000bb1';

const retroCase: RetroCase = {
  id: C1,
  employmentId: '018f0000-0000-7000-8000-0000000abcdef',
  personId: 'p1',
  legalEntityId: LE,
  originPeriodMonth: '2026-09-01',
  causes: ['ATTENDANCE'],
  causeRefs: [],
  status: 'DETECTED',
  detectedAt: '2026-11-02T03:00:00Z',
  version: 1,
};

const handlers = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE01', current: { shortName: 'Cty A' } }])),
  http.get(`${API}/payroll/retro/cases`, () => HttpResponse.json([retroCase])),
  http.get(`${API}/payroll/retro/report`, () => HttpResponse.json([])),
];

describe('RetroPage', () => {
  it('lists the waiting cases, detects new ones and cancels one with a reason', async () => {
    let detectBody: unknown;
    let cancelBody: unknown;
    server.use(
      ...handlers,
      http.post(`${API}/payroll/retro/detect`, async ({ request }) => {
        detectBody = await request.json();
        return HttpResponse.json({ detected: 2, cases: [] });
      }),
      http.post(`${API}/payroll/retro/cases/${C1}/cancel`, async ({ request }) => {
        cancelBody = await request.json();
        return HttpResponse.json({ ...retroCase, status: 'CANCELLED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RetroPage />);
    expect(await screen.findByText('09/2026')).toBeInTheDocument();
    expect(screen.getByText('Attendance changed')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Detect now' }));
    await waitFor(() => expect(detectBody).toEqual({ legalEntityId: null }));
    expect((await screen.findAllByText('2 new retro cases')).length).toBeGreaterThan(0);

    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Đã xử lý tay');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(cancelBody).toEqual({ reason: 'Đã xử lý tay' }));
  });

  it('hides the detect and cancel actions without the run update permission', async () => {
    server.use(...handlers, http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.RUN_VIEW))));
    await changeLanguage('en');
    renderPage(<RetroPage />);
    expect(await screen.findByText('09/2026')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Detect now' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancel' })).not.toBeInTheDocument();
  });
});
