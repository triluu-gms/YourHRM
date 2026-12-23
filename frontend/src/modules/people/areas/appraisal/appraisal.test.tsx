import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import { nextPhases, type AppraisalView, type CycleView } from './api';
import { AppraisalCyclesPage } from './AppraisalCyclesPage';
import { MyAppraisalsPage } from './MyAppraisalsPage';

const CYCLE = '018f0000-0000-7000-8000-0000000000a1';
const TEMPLATE = '018f0000-0000-7000-8000-0000000000a2';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: [...meFixture.permissions, ...codes.map((code) => ({ code, scopes: scope }))] });

const cycle: CycleView = {
  id: CYCLE,
  code: 'AP2026',
  name: 'Annual 2026',
  cycleType: 'ANNUAL',
  periodStart: '2026-01-01',
  periodEnd: '2026-12-31',
  templateId: TEMPLATE,
  phase: 'PLANNING',
  appraisalCount: 0,
  version: 0,
};

describe('appraisal', () => {
  it('moves forward only and never jumps to CLOSED', () => {
    expect(nextPhases('PLANNING')).toEqual([]);
    expect(nextPhases('MANAGER_REVIEW')).toEqual(['CALIBRATION']);
    expect(nextPhases('CLOSED')).toEqual([]);
  });

  it('lists cycles and launches a planned one', async () => {
    let launched: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.APPRAISAL_VIEW, P.APPRAISAL_UPDATE))),
      http.get(`${API}/people/appraisal-cycles`, () => HttpResponse.json([cycle])),
      http.get(`${API}/people/appraisal-templates`, () => HttpResponse.json([])),
      http.post(`${API}/people/appraisal-cycles/${CYCLE}/launch`, async ({ request }) => {
        launched = await request.json();
        return HttpResponse.json({ cycle: { ...cycle, phase: 'GOAL_SETTING', appraisalCount: 3 }, created: 3, skippedExisting: 0 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppraisalCyclesPage />);
    expect(await screen.findByText('Annual 2026')).toBeInTheDocument();
    expect(screen.getByText('Planning')).toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Launch' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(launched).toEqual({ version: 0 }));
    expect(await screen.findByText('3 appraisal(s) created')).toBeInTheDocument();
  });

  it('shows my appraisals in Vietnamese', async () => {
    const mine: AppraisalView = {
      id: '018f0000-0000-7000-8000-0000000000a3',
      employmentId: '018f0000-0000-7000-8000-0000000000a4',
      employeeNo: 'NV0001',
      employeeName: 'Nguyễn Văn An',
      appraisalType: 'ANNUAL',
      cycleCode: 'AP2026',
      periodStart: '2026-01-01',
      periodEnd: '2026-12-31',
      status: 'GOAL_SETTING',
      version: 0,
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me())),
      http.get(`${API}/people/me/appraisals`, () => HttpResponse.json([mine])),
    );
    await changeLanguage('vi');
    renderPage(<MyAppraisalsPage />);
    expect(await screen.findByText('AP2026')).toBeInTheDocument();
  });
});
