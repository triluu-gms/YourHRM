import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meFixture, meWith } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { EmployeeProfile } from '../../common';
import type { BatchView, Eligibility, ItemView, TeamMember, TimelineEntry } from './api';
import { MassChangeDetailPage } from './MassChangeDetailPage';
import { GradeProgressionPage } from './GradeProgressionPage';
import { MssTeamPage, teamTree } from './MssPages';
import { TimelineTab } from './tabs';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';
const BATCH = '018f0000-0000-7000-8000-0000000000b1';
const ITEM = '018f0000-0000-7000-8000-0000000000c1';

const lookups = [http.get(`${API}/core/me`, () => HttpResponse.json(meFixture)), http.get(`${API}/core/*`, () => HttpResponse.json([]))];

const batch: BatchView = {
  id: BATCH,
  kind: 'MASS_CHANGE',
  title: 'Move to U2',
  legalEntityId: null,
  reasonCode: 'TRANSFER',
  effectiveDate: '2026-12-01',
  template: {},
  status: 'COMPLETED_WITH_ERRORS',
  total: 3,
  pending: 0,
  applied: 2,
  failed: 1,
  skipped: 0,
  runCount: 1,
};
const failed: ItemView = {
  id: ITEM,
  employmentId: EMP,
  employeeNo: 'NV0003',
  fullName: 'Phạm Muộn',
  target: {},
  status: 'FAILED',
  errorCode: 'no-assignment-at-date',
  errorMessage: 'No primary assignment',
  attempts: 1,
};

describe('MassChangeDetailPage', () => {
  it('shows progress, the failed row with its error, and skips it', async () => {
    let skipped = false;
    server.use(
      ...lookups,
      http.get(`${API}/people/mass-changes/${BATCH}`, () => HttpResponse.json(batch)),
      http.get(`${API}/people/mass-changes/${BATCH}/items`, () => HttpResponse.json([failed])),
      http.post(`${API}/people/mass-changes/${BATCH}/items/${ITEM}/skip`, () => {
        skipped = true;
        return HttpResponse.json({ ...failed, status: 'SKIPPED' });
      }),
    );
    await changeLanguage('en');
    renderPage(<MassChangeDetailPage batchId={BATCH} />);

    expect((await screen.findAllByText('Move to U2')).length).toBeGreaterThan(0);
    expect(screen.getAllByText('Completed with errors').length).toBeGreaterThan(0);
    expect(screen.getByRole('button', { name: 'Re-run failed rows' })).toBeInTheDocument();
    const row = (await screen.findByText(/NV0003/)).closest('tr')!;
    expect(within(row).getByText('The employee has no primary assignment on the effective date.')).toBeInTheDocument();

    await userEvent.click(within(row).getByRole('button', { name: 'Skip' }));
    await userEvent.click(await screen.findByRole('button', { name: /ok|yes|confirm/i }));
    await waitFor(() => expect(skipped).toBe(true));
  });
});

describe('TimelineTab', () => {
  it('lists events with category and decision link', async () => {
    const entries: TimelineEntry[] = [
      {
        id: 'x1',
        category: 'ASSIGNMENT',
        eventType: 'people.AssignmentChanged',
        effectiveDate: '2026-12-01',
        recordedAt: '2026-12-01T03:00:00Z',
        sourceDocumentKind: 'DECISION',
        sourceDocumentId: '018f0000-0000-7000-8000-0000000000d1',
        retro: true,
        summary: {},
      },
    ];
    server.use(...lookups, http.get(`${API}/people/employments/${EMP}/timeline`, () => HttpResponse.json(entries)));
    await changeLanguage('en');
    const profile = { employment: { employmentId: EMP }, person: { id: PERSON } } as unknown as EmployeeProfile;
    renderPage(<TimelineTab employmentId={EMP} personId={PERSON} profile={profile} />);

    expect(await screen.findByRole('link', { name: 'Decision' })).toBeInTheDocument();
    expect(screen.getAllByText('Assignment').length).toBeGreaterThan(0);
    expect(screen.getByText('Retro')).toBeInTheDocument();
  });
});

const member = (id: string, no: string, manager: string | null, direct: boolean): TeamMember => ({
  employmentId: id,
  employeeNo: no,
  fullName: `Name ${no}`,
  managerEmploymentId: manager,
  direct,
  status: 'ACTIVE',
  hireDate: '2025-01-01',
});

describe('MSS', () => {
  it('builds the org chart under each manager', () => {
    const tree = teamTree([member('a', 'A', 'boss', true), member('b', 'B', 'a', false)]);
    expect(tree).toHaveLength(1);
    expect(tree[0]?.children[0]?.key).toBe('b');
  });

  it('lists my team and hides the change action without the permission', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith('hr.mss.team.view'))),
      http.get(`${API}/core/*`, () => HttpResponse.json([])),
      http.get(`${API}/people/mss/team`, () =>
        HttpResponse.json({ managerEmploymentIds: ['boss'], asOf: '2026-12-22', members: [member('a', 'NV01', 'boss', true)] }),
      ),
    );
    await changeLanguage('en');
    renderPage(<MssTeamPage />);
    expect(await screen.findByText('NV01 – Name NV01')).toBeInTheDocument();
    expect(screen.getByText('Direct')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Request change' })).not.toBeInTheDocument();
  });
});

describe('GradeProgressionPage', () => {
  it('lists who is due and proposes the steps', async () => {
    const due: Eligibility[] = [
      {
        employmentId: EMP,
        employeeNo: 'NV0001',
        fullName: 'Nguyễn An',
        legalEntityId: 'le',
        gradeId: null,
        gradeStart: '2025-12-01',
        intervalMonths: 12,
        extensionMonths: 0,
        eligibleOn: '2026-12-01',
        nextGradeId: null,
        due: true,
      },
    ];
    let proposed = 0;
    server.use(
      ...lookups,
      http.get(`${API}/people/grade-progression/due`, () => HttpResponse.json(due)),
      http.get(`${API}/people/grade-progression/rules`, () => HttpResponse.json([])),
      http.post(`${API}/people/grade-progression/proposals`, () => {
        proposed++;
        return HttpResponse.json([batch, { ...batch, id: 'other' }]);
      }),
    );
    await changeLanguage('en');
    renderPage(<GradeProgressionPage />);
    expect(await screen.findByText('NV0001 – Nguyễn An')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Propose steps' }));
    await waitFor(() => expect(proposed).toBe(1));
  });
});
