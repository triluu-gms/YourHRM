import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { ChecklistTemplateView, ChecklistView, Dashboard } from './api';
import { ChecklistTemplateEditorPage, ChecklistTemplatesPage } from './ChecklistTemplatesPage';
import { ChecklistDashboardPage } from './ChecklistDashboardPage';

const TPL = '018f0000-0000-7000-8000-0000000000c1';
const EMP = '018f0000-0000-7000-8000-0000000000c2';
const CL = '018f0000-0000-7000-8000-0000000000c3';

const template: ChecklistTemplateView = {
  id: TPL,
  code: 'ONB_STD',
  eventType: 'ONBOARDING',
  legalEntityId: null,
  employeeCategoryCode: null,
  name: 'Tiếp nhận chuẩn',
  tasks: [{ title: 'Cấp laptop', ownerRole: 'IT', dueOffsetDays: -2, mandatory: true, requiresAttachment: false, category: 'ASSET' }],
  active: true,
  version: 3,
};

const lookups = [
  http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
  http.get(`${API}/core/employee-categories`, () => HttpResponse.json([])),
];

describe('ChecklistTemplatesPage (BR-PPL-060)', () => {
  it('lists templates and filters by event', async () => {
    const events: (string | null)[] = [];
    server.use(
      ...lookups,
      http.get(`${API}/people/checklist-templates`, ({ request }) => {
        events.push(new URL(request.url).searchParams.get('eventType'));
        return HttpResponse.json([template]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistTemplatesPage />);
    expect(await screen.findByText('Tiếp nhận chuẩn')).toBeInTheDocument();
    expect(screen.getByText('ONB_STD')).toBeInTheDocument();
    await user.click(screen.getByRole('combobox', { name: 'Type' }));
    await user.click(await screen.findByTitle('Offboarding'));
    await waitFor(() => expect(events).toContain('OFFBOARDING'));
  });

  it('creates a template with its tasks', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.post(`${API}/people/checklist-templates`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...template, id: 'new-id' }, { status: 201 });
      }),
      http.get(`${API}/people/checklist-templates/new-id`, () => HttpResponse.json(template)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistTemplateEditorPage templateId="new" />);

    await user.type(await screen.findByLabelText('Template name'), 'Offboarding IT');
    await user.click(screen.getByRole('combobox', { name: 'Type' }));
    await user.click(await screen.findByTitle('Offboarding'));
    await user.type(screen.getByLabelText('Task'), 'Thu hồi laptop');
    const owner = screen.getByRole('combobox', { name: 'Owner' });
    await user.clear(owner);
    await user.type(owner, 'it');
    const due = screen.getByLabelText('Due (days)');
    await user.clear(due);
    await user.type(due, '-1');
    await user.click(screen.getByRole('checkbox', { name: 'Attachment required' }));
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() =>
      expect(body).toMatchObject({
        eventType: 'OFFBOARDING',
        name: 'Offboarding IT',
        active: true,
        version: null,
        tasks: [{ title: 'Thu hồi laptop', ownerRole: 'IT', dueOffsetDays: -1, mandatory: true, requiresAttachment: true, category: 'GENERAL' }],
      }),
    );
  }, 30_000);

  it('updates with the version and shows task problems on the task', async () => {
    let body: unknown;
    server.use(
      ...lookups,
      http.get(`${API}/people/checklist-templates/${TPL}`, () => HttpResponse.json(template)),
      http.put(`${API}/people/checklist-templates/${TPL}`, async ({ request }) => {
        body = await request.json();
        return problem(422, 'invalid-tasks', 'Some tasks are invalid', {
          problems: [{ index: 0, field: 'dueOffsetDays', message: 'The due offset lies within ±365 days' }],
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistTemplateEditorPage templateId={TPL} />);
    expect(await screen.findByDisplayValue('Cấp laptop')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ version: 3, code: 'ONB_STD', tasks: [{ title: 'Cấp laptop', ownerRole: 'IT', dueOffsetDays: -2 }] }));
    expect(await screen.findByText('The due offset lies within ±365 days')).toBeInTheDocument();
  }, 30_000);
});

describe('Checklist dashboard: start a checklist and add a task (BR-PPL-060)', () => {
  const dashboard: Dashboard = {
    countsByEvent: {
      ONBOARDING: { open: 0, overdue: 0, completed: 0 },
      OFFBOARDING: { open: 0, overdue: 0, completed: 0 },
      TRANSFER: { open: 0, overdue: 0, completed: 0 },
    },
    checklists: [],
  };
  const progress = { total: 0, done: 0, open: 0, overdue: 0, mandatoryOpen: 0, clearanceTotal: 0, clearanceOpen: 0 };
  const opened: ChecklistView = {
    id: CL,
    employmentId: EMP,
    employeeNo: 'NV0009',
    employeeName: 'Trần Thị Bình',
    eventType: 'ONBOARDING',
    status: 'OPEN',
    progress,
    tasks: [],
    version: 1,
  };

  it('opens a checklist for an employee from a chosen template', async () => {
    let openBody: unknown;
    server.use(
      http.get(`${API}/people/checklists/dashboard`, () => HttpResponse.json(dashboard)),
      http.get(`${API}/people/checklist-templates`, () => HttpResponse.json([template])),
      http.get(`${API}/people/employees`, () =>
        HttpResponse.json({ items: [{ employmentId: EMP, personId: 'p', employeeNo: 'NV0009', fullName: 'Trần Thị Bình' }], total: 1, page: 0, size: 20 }),
      ),
      http.post(`${API}/people/employments/${EMP}/checklists`, async ({ request }) => {
        openBody = await request.json();
        return HttpResponse.json(opened, { status: 201 });
      }),
      http.get(`${API}/people/checklists/${CL}`, () => HttpResponse.json(opened)),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistDashboardPage />);

    await user.click(await screen.findByRole('button', { name: /Start checklist/ }));
    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('combobox', { name: 'Employee' }));
    await user.click(await screen.findByTitle('NV0009 – Trần Thị Bình'));
    await user.click(within(drawer).getByRole('combobox', { name: 'Template' }));
    await user.click(await screen.findByTitle('ONB_STD – Tiếp nhận chuẩn'));
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(openBody).toEqual({ eventType: 'ONBOARDING', templateId: TPL, anchorDate: null }));
    expect(await screen.findByText('Onboarding · NV0009')).toBeInTheDocument();
  }, 30_000);

  it('adds an ad-hoc task to an open checklist', async () => {
    let taskBody: unknown;
    server.use(
      http.get(`${API}/people/checklists/dashboard`, () =>
        HttpResponse.json({ ...dashboard, checklists: [{ ...opened, nextDueDate: null }] }),
      ),
      http.get(`${API}/people/checklists/${CL}`, () => HttpResponse.json(opened)),
      http.post(`${API}/people/checklists/${CL}/tasks`, async ({ request }) => {
        taskBody = await request.json();
        return HttpResponse.json(opened);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ChecklistDashboardPage />);

    await user.click(await screen.findByText('NV0009 · Trần Thị Bình'));
    await user.click(await screen.findByRole('button', { name: /Add task/ }));
    const taskDrawer = (await screen.findAllByRole('dialog')).at(-1)!;
    await user.type(within(taskDrawer).getByLabelText('Task'), 'Ký cam kết bảo mật');
    await user.click(within(taskDrawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(taskBody).toMatchObject({ title: 'Ký cam kết bảo mật', ownerRole: 'HR', mandatory: true, requiresAttachment: false, category: 'GENERAL' }),
    );
  }, 30_000);
});
