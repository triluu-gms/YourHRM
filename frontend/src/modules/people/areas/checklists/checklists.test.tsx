import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { ChecklistView, Dashboard } from './api';
import { ChecklistDashboardPage } from './ChecklistDashboardPage';

const CL = '018f0000-0000-7000-8000-0000000000b1';
const TASK = '018f0000-0000-7000-8000-0000000000b2';
const progress = { total: 2, done: 1, open: 1, overdue: 1, mandatoryOpen: 1, clearanceTotal: 1, clearanceOpen: 1 };

const dashboard: Dashboard = {
  countsByEvent: {
    ONBOARDING: { open: 0, overdue: 0, completed: 0 },
    OFFBOARDING: { open: 1, overdue: 1, completed: 0 },
    TRANSFER: { open: 0, overdue: 0, completed: 0 },
  },
  checklists: [
    {
      id: CL,
      employmentId: '018f0000-0000-7000-8000-0000000000e1',
      employeeNo: 'NV0001',
      employeeName: 'Nguyễn Văn An',
      eventType: 'OFFBOARDING',
      title: 'Nghỉ việc chuẩn',
      anchorDate: '2027-01-31',
      status: 'OPEN',
      progress,
      nextDueDate: '2027-01-30',
    },
  ],
};

const checklist: ChecklistView = {
  ...dashboard.checklists[0]!,
  tasks: [
    {
      id: TASK,
      seq: 1,
      title: 'Thu hồi laptop',
      ownerRoleCode: 'IT',
      dueDate: '2027-01-30',
      mandatory: true,
      requiresAttachment: false,
      status: 'OPEN',
      overdue: true,
      canAct: true,
      version: 2,
    },
  ],
  version: 1,
};

describe('ChecklistDashboardPage', () => {
  it('shows counts and progress, filters by type and completes a task', async () => {
    let eventType: string | null = null;
    let body: unknown;
    server.use(
      http.get(`${API}/people/checklists/dashboard`, ({ request }) => {
        eventType = new URL(request.url).searchParams.get('eventType');
        return HttpResponse.json(dashboard);
      }),
      http.get(`${API}/people/checklists/${CL}`, () => HttpResponse.json(checklist)),
      http.post(`${API}/people/checklist-tasks/${TASK}/complete`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(checklist);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistDashboardPage />);
    expect(await screen.findByText('NV0001 · Nguyễn Văn An')).toBeInTheDocument();
    expect(screen.getByText(/Offboarding: 1 open · 1 overdue · 0 completed/)).toBeInTheDocument();

    await user.click(screen.getByRole('combobox', { name: 'Type' }));
    await user.click(await screen.findByTitle('Offboarding'));
    await waitFor(() => expect(eventType).toBe('OFFBOARDING'));

    await user.click(screen.getByText('NV0001 · Nguyễn Văn An'));
    expect(await screen.findByText('Thu hồi laptop')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Complete' }));
    await waitFor(() => expect(body).toEqual({ version: 2, note: null }));
  });
});
