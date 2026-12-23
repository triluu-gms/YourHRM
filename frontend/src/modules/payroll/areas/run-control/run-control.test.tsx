import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meWith } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { PayrollPermissions as P } from '../../permissions';
import type { Run } from '../runs/api';
import type { CloseRule, Reversal } from './api';
import { CloseRulesPage } from './CloseRulesPage';
import { RunControlTab } from './RunControlTab';

const RUN = '018f0000-0000-7000-8000-000000000c01';
const REV = '018f0000-0000-7000-8000-000000000c02';

const paidRun = { id: RUN, runNo: 'R-2027-01', runType: 'REGULAR', status: 'PAID', subtypeCode: null } as unknown as Run;

const pending: Reversal = {
  id: REV,
  originalRunId: RUN,
  reason: 'Sai lương cơ bản',
  requestedBy: 'u1',
  requestedAt: '2027-02-06T03:00:00Z',
  status: 'PENDING',
};

const scope = (mode: 'LIVE' | 'SIMULATION') =>
  http.get(`${API}/payroll/run-scopes/${RUN}`, () =>
    HttpResponse.json({ runId: RUN, scopeKind: 'SUBSET', mode, population: {}, note: null }),
  );
const preview = http.get(`${API}/payroll/close-rules/runs/${RUN}/preview`, () =>
  HttpResponse.json({ outcome: 'BLOCKED', findings: [{ code: 'BANK_FILE_MISSING', level: 'BLOCK', count: 1, maxCount: 0, fired: true }] }),
);

describe('RunControlTab', () => {
  it('shows the scope and close check of a paid run and requests a reversal with a reason', async () => {
    let body: unknown;
    let reversals: Reversal[] = [];
    server.use(
      scope('SIMULATION'),
      preview,
      http.get(`${API}/payroll/runs/${RUN}/reversals`, () => HttpResponse.json(reversals)),
      http.post(`${API}/payroll/runs/${RUN}/reversals`, async ({ request }) => {
        body = await request.json();
        reversals = [pending];
        return HttpResponse.json(pending);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<RunControlTab run={paidRun} />);
    expect(await screen.findByText('Simulation')).toBeInTheDocument();
    expect(screen.getByText('Subset')).toBeInTheDocument();
    expect(await screen.findByText('The close is blocked')).toBeInTheDocument();
    expect(screen.getByText('Bank payment file not produced')).toBeInTheDocument();
    expect(await screen.findByText('No reversal requested.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Request reversal' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Reason'), 'Sai lương cơ bản');
    await user.click(within(modal).getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Sai lương cơ bản' }));
    expect(await screen.findByText('Waiting for approval')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request reversal' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Withdraw' })).toBeInTheDocument();
  });

  it('hides the reversal actions without the reverse permission', async () => {
    server.use(
      scope('LIVE'),
      preview,
      http.get(`${API}/payroll/runs/${RUN}/reversals`, () => HttpResponse.json([pending])),
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.RUN_VIEW))),
    );
    await changeLanguage('en');
    renderPage(<RunControlTab run={paidRun} />);
    expect(await screen.findByText('Waiting for approval')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request reversal' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
  });
});

describe('CloseRulesPage', () => {
  it('lists the catalogue in Vietnamese and saves a new level for a rule', async () => {
    let saved: unknown;
    const rule: CloseRule = { id: 'r1', legalEntityId: null, code: 'GL_NOT_EXPORTED', level: 'WARN', maxCount: 0, version: 3 };
    server.use(
      http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
      http.get(`${API}/payroll/close-rules/catalogue`, () =>
        HttpResponse.json([
          { code: 'BANK_FILE_MISSING', suggestedLevel: 'BLOCK' },
          { code: 'GL_NOT_EXPORTED', suggestedLevel: 'WARN' },
        ]),
      ),
      http.get(`${API}/payroll/close-rules`, () => HttpResponse.json([rule])),
      http.put(`${API}/payroll/close-rules`, async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json({ ...rule, level: 'BLOCK', version: 4 });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<CloseRulesPage />);
    expect(await screen.findByText('Chưa xuất bút toán GL')).toBeInTheDocument();
    await changeLanguage('en');
    expect(await screen.findByText('GL journal not exported')).toBeInTheDocument();

    await user.click(screen.getByRole('combobox', { name: 'Level GL_NOT_EXPORTED' }));
    await user.click(await screen.findByTitle('Block'));
    await waitFor(() =>
      expect(saved).toEqual({ legalEntityId: null, ruleCode: 'GL_NOT_EXPORTED', level: 'BLOCK', maxCount: 0, version: 3 }),
    );
  });
});
