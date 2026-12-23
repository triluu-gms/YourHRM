import { afterEach, describe, expect, it } from 'vitest';
import dayjs from 'dayjs';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { USER_ID } from '@/test/fixtures';
import { render, renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { DefinitionView, DelegationView, ProcessTypeView, StepTemplate, TaskItem } from './api';
import { allKeys, cleanStep, effectivePermission, newStep, parseHours, validateDesign } from './designer';
import { TasksPage } from './TasksPage';
import { DelegationsPage } from './DelegationsPage';
import { ApprovalLinkPage, tokenFromHash } from './ApprovalLinkPage';
import { DefinitionDetailPage } from './DefinitionDetailPage';
import { DesignerDrawer } from './DesignerDrawer';
import { InstanceDetailPage } from './InstanceDetailPage';

const INSTANCE = '018f0000-0000-7000-8000-0000000005a1';
const TASK = '018f0000-0000-7000-8000-0000000005a2';
const DELEGATE = '018f0000-0000-7000-8000-0000000005a3';
const DELEGATION = '018f0000-0000-7000-8000-0000000005a4';
const DEFINITION = '018f0000-0000-7000-8000-0000000005b1';
const DRAFT = '018f0000-0000-7000-8000-0000000005b2';
const TOKEN = '018f0000-0000-7000-8000-000000000001.018f0000-0000-7000-8000-0000000005c1.c2VjcmV0c2VjcmV0.c2lnbmF0dXJl';

const ctx = { conditionFields: ['leaveType'], allowsAutoApprove: false };

const processTypes: ProcessTypeView[] = [
  {
    code: 'att.LEAVE_REQUEST',
    ownerModule: 'att',
    nameVi: 'Đề nghị nghỉ phép',
    nameEn: 'Leave request',
    conditionFields: ['leaveType'],
    allowedActions: ['RETURN'],
    allowsAutoApprove: false,
    requiresStepUp: false,
    active: true,
    hasVendorDefault: true,
  },
];

const step = (key: string, extra: Partial<StepTemplate> = {}): StepTemplate => ({
  stepKey: key,
  nameVi: `Bước ${key}`,
  resolver: { type: 'LINE_MANAGER', params: {} },
  allowReturn: true,
  ...extra,
});

/** Clicks an option in the open select dropdown (the last one: closed dropdowns stay in the DOM). */
async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const els = document.querySelectorAll(
      `.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`,
    );
    expect(els.length).toBeGreaterThan(0);
    return els[els.length - 1] as HTMLElement;
  });
  await user.click(option);
}

// ---------------------------------------------------------------------------------------------- designer helpers

describe('designer helpers (mirror WorkflowDefinitionService.validate)', () => {
  it('accepts a valid design with parallel branches, conditions and an SLA', () => {
    const parallel = newStep(['s1'], 'PARALLEL');
    const steps: StepTemplate[] = [
      step('s1', { skipIf: [{ field: 'leaveType', op: 'EQ', values: ['ANNUAL'] }], slaHours: 16, reminderHours: [4, 8], onBreach: 'ESCALATE' }),
      { ...parallel, nameVi: 'Song song', branches: parallel.branches!.map((b) => ({ ...b, steps: b.steps.map((s) => ({ ...s, nameVi: 'x' })) })) },
    ];
    expect(validateDesign(steps, ctx)).toEqual([]);
    expect(allKeys(steps)).toContain(`branch:${parallel.stepKey}a`);
  });

  it('reports the server rules: duplicate keys, one branch, reminders after the SLA, auto-approve, unknown fields', () => {
    const codes = (steps: StepTemplate[]) => validateDesign(steps, ctx).map((e) => e.code);
    expect(codes([step('a'), step('a')])).toContain('duplicateKey');
    expect(
      codes([{ stepKey: 'p', nameVi: 'P', resolver: null, allowReturn: false, stepType: 'PARALLEL', branches: [{ branchKey: 'x', nameVi: 'X', steps: [step('x1')] }] }]),
    ).toContain('fewBranches');
    expect(codes([step('a', { slaHours: 8, reminderHours: [4, 8] })])).toContain('remindersOrder');
    expect(codes([step('a', { slaHours: 8, onBreach: 'AUTO_APPROVE' })])).toContain('autoApproveNotAllowed');
    expect(codes([step('a', { onBreach: 'ESCALATE' })])).toContain('breachNeedsSla');
    expect(codes([step('a', { stepType: 'FYI', slaHours: 4 })])).toContain('fyiSla');
    expect(codes([step('a', { skipIf: [{ field: 'salary', op: 'GT', values: ['1'] }] })])).toContain('unknownField');
    expect(codes([step('a', { resolver: { type: 'USER', params: {} } })])).toContain('paramRequired');
  });

  it('cleans a step to the minimal JSON and parses reminder hours', () => {
    expect(cleanStep(step('a', { nameVi: ' A ', stepType: 'FYI', allowReturn: true, skipIf: [], slaHours: 4 }))).toEqual({
      stepKey: 'a',
      nameVi: 'A',
      nameEn: null,
      resolver: { type: 'LINE_MANAGER', params: {} },
      allowReturn: false,
      stepType: 'FYI',
    });
    expect(parseHours('4, 8 ,, 16')).toEqual([4, 8, 16]);
  });
});

// ---------------------------------------------------------------------------------------------- inbox

const task: TaskItem = {
  taskId: TASK,
  instanceId: INSTANCE,
  processTypeCode: 'att.LEAVE_REQUEST',
  processNameVi: 'Đề nghị nghỉ phép',
  processNameEn: 'Leave request',
  stepNo: 1,
  stepKey: 'info',
  stepNameVi: 'Thông báo',
  requesterUserId: DELEGATE,
  requesterName: 'Trần Thị B',
  submittedAt: '2026-12-01T03:00:00Z',
  assignedAt: '2026-12-01T03:00:00Z',
  instanceStatus: 'IN_PROGRESS',
  summary: {},
  stepType: 'FYI',
  dueAt: '2026-12-02T03:00:00Z',
  overdue: true,
  onBehalfOfName: 'Nguyễn Văn A',
};

describe('TasksPage (P2 markers)', () => {
  it('marks FYI, delegated and overdue tasks and acknowledges an FYI task', async () => {
    let acted: unknown;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json(processTypes)),
      http.get(`${API}/core/workflow/tasks`, () => HttpResponse.json([task])),
      http.get(`${API}/core/workflow/instances/${INSTANCE}`, () =>
        HttpResponse.json({ allowedActions: ['ACKNOWLEDGE', 'COMMENT'], approverChain: [], tasks: [], trail: [], userNames: {}, summary: {} }),
      ),
      http.post(`${API}/core/workflow/tasks/${TASK}/actions`, async ({ request }) => {
        acted = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TasksPage />, { path: '/core/workflow/tasks' });

    const row = (await screen.findByText('Leave request')).closest('tr')!;
    expect(within(row).getByText('For information')).toBeInTheDocument();
    expect(within(row).getByText('On behalf of Nguyễn Văn A')).toBeInTheDocument();
    expect(within(row).getByText('Overdue')).toBeInTheDocument();

    await user.click(within(row).getByRole('button', { name: 'Acknowledge' }));
    const drawer = await screen.findByRole('dialog');
    await user.click((await within(drawer).findByRole('radio', { name: 'Acknowledge' })).closest('label')!);
    await user.click(within(drawer).getByRole('button', { name: 'Execute' }));
    await waitFor(() => expect(acted).toMatchObject({ action: 'ACKNOWLEDGE' }));
  }, 30_000);
});

// ---------------------------------------------------------------------------------------------- delegation

const delegation: DelegationView = {
  id: DELEGATION,
  delegatorUserId: USER_ID,
  delegatorName: 'Admin',
  delegateUserId: DELEGATE,
  delegateName: 'Trần Thị B',
  processTypeCodes: ['att.LEAVE_REQUEST'],
  includePending: true,
  validFrom: '2026-12-22',
  validTo: '2027-01-01',
  reason: 'Nghỉ phép',
  source: 'SELF',
  status: 'ACTIVE',
  createdAt: '2026-12-22T01:00:00Z',
  pendingAppliedAt: '2026-12-22T01:00:00Z',
  current: true,
};

describe('DelegationsPage', () => {
  it('lists my delegations (end shown inclusive), creates one and revokes one', async () => {
    let created: unknown;
    let revoked = false;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json(processTypes)),
      http.get(`${API}/core/workflow/delegations/mine`, () => HttpResponse.json([delegation])),
      http.get(`${API}/core/users`, () =>
        HttpResponse.json({ items: [{ id: DELEGATE, login: 'btran', displayName: 'Trần Thị B', email: null, status: 'ACTIVE' }], total: 1, page: 0, size: 20 }),
      ),
      http.post(`${API}/core/workflow/delegations`, async ({ request }) => {
        created = await request.json();
        return HttpResponse.json(delegation, { status: 201 });
      }),
      http.post(`${API}/core/workflow/delegations/${DELEGATION}/revoke`, () => {
        revoked = true;
        return HttpResponse.json({ ...delegation, status: 'REVOKED', current: false });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DelegationsPage />, { path: '/core/workflow/delegations' });

    const row = (await screen.findByText('Trần Thị B')).closest('tr')!;
    expect(within(row).getByText('22/12/2026 – 31/12/2026')).toBeInTheDocument(); // validTo is exclusive
    expect(within(row).getByText('Leave request')).toBeInTheDocument();
    expect(within(row).getByText('In effect')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /New delegation/ }));
    const drawer = await screen.findByRole('dialog');
    const picker = within(drawer).getAllByRole('combobox')[0]!;
    await user.click(picker);
    await user.type(picker, 'btran');
    await pickOption('Trần Thị B (btran)', user);
    await user.click(within(drawer).getByRole('button', { name: 'Delegate' }));
    await waitFor(() => expect(created).toBeDefined());
    expect(created).toEqual({
      delegateUserId: DELEGATE,
      processTypeCodes: null,
      includePending: true,
      validFrom: dayjs().format('YYYY-MM-DD'),
      validTo: null,
      reason: null,
    });

    await user.click(within(row).getByRole('button', { name: /Revoke the delegation to Trần Thị B/ }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(revoked).toBe(true));
  }, 40_000);
});

// ---------------------------------------------------------------------------------------------- e-mail link page

describe('ApprovalLinkPage', () => {
  afterEach(() => window.history.replaceState(null, '', '/'));

  it('reads the token from the fragment only', () => {
    expect(tokenFromHash(`#${TOKEN}`)).toBe(TOKEN);
    expect(tokenFromHash('#short')).toBeNull();
    expect(tokenFromHash('#a b<script>aaaaaaaaaaaaaaaaaaaa')).toBeNull();
  });

  it('shows the request, requires a reason to reject, and rejects through the link', async () => {
    let acted: Record<string, unknown> | undefined;
    const view = {
      processNameVi: 'Đề nghị nghỉ phép',
      processNameEn: 'Leave request',
      stepNameVi: 'Quản lý trực tiếp',
      stepNameEn: 'Line manager',
      requesterName: 'Trần Thị B',
      submittedAt: '2026-12-22T01:00:00Z',
      expiresAt: '2026-12-25T01:00:00Z',
      state: 'PENDING',
      actions: ['APPROVE', 'REJECT'],
      locale: 'en-US',
    };
    server.use(
      http.post('/api/v1/core/workflow-links/open', () => HttpResponse.json(view)),
      http.post('/api/v1/core/workflow-links/act', async ({ request }) => {
        acted = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...view, state: 'DECIDED', actions: [] });
      }),
    );
    window.history.replaceState(null, '', `/approval-link#${TOKEN}`);
    const user = userEvent.setup();
    render(<ApprovalLinkPage />);

    expect(await screen.findByText('Leave request')).toBeInTheDocument();
    expect(screen.getByText('Trần Thị B')).toBeInTheDocument();
    expect(window.location.hash).toBe(''); // the token leaves the address bar

    await user.click(screen.getByRole('button', { name: /Reject/ }));
    await user.click(screen.getByRole('button', { name: /Confirm rejection/ }));
    expect(await screen.findByRole('alert')).toHaveTextContent('A reason is required to reject.');
    await user.type(screen.getByLabelText('Reason for rejecting'), 'Trùng lịch');
    await user.click(screen.getByRole('button', { name: /Confirm rejection/ }));

    expect(await screen.findByText('Request rejected')).toBeInTheDocument();
    expect(acted).toEqual({ token: TOKEN, action: 'REJECT', comment: 'Trùng lịch' });
  }, 30_000);

  it('explains an invalid or used link without asking to sign in again', async () => {
    server.use(
      http.post('/api/v1/core/workflow-links/open', () =>
        HttpResponse.json({ code: 'action-link-invalid', status: 401 }, { status: 401 }),
      ),
    );
    await changeLanguage('en');
    window.history.replaceState(null, '', `/approval-link#${TOKEN}`);
    render(<ApprovalLinkPage />);
    expect(await screen.findByText('The link is invalid, used or expired')).toBeInTheDocument();
  });
});

// ---------------------------------------------------------------------------------------------- designer UI

const definition: DefinitionView = {
  id: DEFINITION,
  processTypeCode: 'att.LEAVE_REQUEST',
  code: 'LEAVE_P2',
  nameVi: 'Nghỉ phép',
  nameEn: 'Leave',
  matchPriority: 100,
  status: 'ACTIVE',
  versions: [
    {
      id: DRAFT,
      versionNo: 2,
      status: 'DRAFT',
      validFrom: '2026-12-22',
      validTo: null,
      conditions: { legalEntityIds: [], orgUnitIds: [], locationIds: [], employeeCategoryIds: [], fields: {} },
      steps: [
        step('lm', { nameVi: 'Quản lý', slaHours: 8, onBreach: 'ESCALATE' }),
        {
          stepKey: 'par',
          nameVi: 'Song song',
          resolver: null,
          allowReturn: false,
          stepType: 'PARALLEL',
          branches: [
            { branchKey: 'fin', nameVi: 'Tài chính', steps: [step('f1', { nameVi: 'Kế toán' })] },
            { branchKey: 'hr', nameVi: 'Nhân sự', steps: [step('h1', { nameVi: 'HR' })] },
          ],
        },
      ],
      onResolverFailure: 'ESCALATE_UP',
      reresolveOnOrgChange: true,
    },
  ],
};

describe('DefinitionDetailPage (designer)', () => {
  it('shows step types, branches and SLA, and publishes a draft from a date', async () => {
    let published: unknown;
    server.use(
      http.get(`${API}/core/workflow-definitions/${DEFINITION}`, () => HttpResponse.json(definition)),
      http.post(`${API}/core/workflow-definitions/${DEFINITION}/versions/${DRAFT}/publish`, async ({ request }) => {
        published = await request.json();
        return HttpResponse.json(definition);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<DefinitionDetailPage definitionId={DEFINITION} />, { path: `/core/workflow-definitions/${DEFINITION}` });

    expect(await screen.findByText('Draft – not in use')).toBeInTheDocument();
    expect(screen.getByText('Parallel branches')).toBeInTheDocument();
    expect(screen.getByText(/Tài chính:/)).toBeInTheDocument();
    expect(screen.getByText('8 h · Escalate to the next manager')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Publish' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Publish' }));
    await waitFor(() => expect(published).toEqual({ validFrom: dayjs().format('YYYY-MM-DD') }));
  }, 30_000);
});

describe('DesignerDrawer', () => {
  it('refuses an invalid design client-side, then saves a draft and previews approvers', async () => {
    let saved: Record<string, unknown> | undefined;
    let previewed: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json(processTypes)),
      http.post(`${API}/core/workflow-definitions/preview`, async ({ request }) => {
        previewed = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({
          chain: [{ stepNo: 1, stepKey: 'lm', nameVi: 'Quản lý', nameEn: null, approvers: [USER_ID], via: 'RESOLVER', reason: null, allowReturn: true, stepType: 'SINGLE' }],
          userNames: { [USER_ID]: 'Nguyễn Quản Lý' },
          error: null,
        });
      }),
      http.post(`${API}/core/workflow-definitions/drafts`, async ({ request }) => {
        saved = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(definition);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const withBadStep: DefinitionView = {
      ...definition,
      versions: [{ ...definition.versions[0]!, steps: [step('lm', { nameVi: 'Quản lý', slaHours: 8, reminderHours: [9] })] }],
    };
    renderPage(<DesignerDrawer open onClose={() => {}} definition={withBadStep} />);

    const drawer = await screen.findByRole('dialog');
    await user.click(within(drawer).getByRole('button', { name: 'Save draft' }));
    expect(await within(drawer).findByText(/reminder hours must be ascending/)).toBeInTheDocument();
    expect(saved).toBeUndefined();

    await user.clear(within(drawer).getByLabelText('Remind after (hours)'));
    await user.type(within(drawer).getByLabelText('Remind after (hours)'), '4');
    await user.click(within(drawer).getByRole('button', { name: /Preview/ }));
    expect(await within(drawer).findByText(/Nguyễn Quản Lý/)).toBeInTheDocument();
    expect(previewed).toMatchObject({ processTypeCode: 'att.LEAVE_REQUEST', steps: [{ stepKey: 'lm', slaHours: 8, reminderHours: [4] }] });

    await user.click(within(drawer).getByRole('button', { name: 'Save draft' }));
    await waitFor(() => expect(saved).toBeDefined());
    expect(saved).toMatchObject({
      processTypeCode: 'att.LEAVE_REQUEST',
      code: 'LEAVE_P2',
      reresolveOnOrgChange: true,
      steps: [{ stepKey: 'lm', nameVi: 'Quản lý', stepType: 'SINGLE', slaHours: 8, reminderHours: [4] }],
    });
  }, 40_000);
});

// ---------------------------------------------------------------------------------------------- step permission (CORE-P2-31)

describe('step approval permission (CORE-P2-31)', () => {
  const withPermission: ProcessTypeView[] = [{ ...processTypes[0]!, approvalPermission: 'att.leave.approve' }];
  const catalogue = [
    { code: 'att.leave.approve', module: 'att', functionCode: 'leave', action: 'approve', nameVi: 'Duyệt nghỉ phép', nameEn: 'Approve leave', sensitive: false, privileged: false, requiresStepUp: false, active: true },
    { code: 'pay.run.approve', module: 'pay', functionCode: 'run', action: 'approve', nameVi: 'Duyệt bảng lương', nameEn: 'Approve payroll', sensitive: false, privileged: false, requiresStepUp: false, active: true },
  ];

  it('keeps a valid step permission, drops it on FYI/PARALLEL and falls back to the process type', () => {
    expect(cleanStep(step('a', { permission: ' pay.run.approve ' })).permission).toBe('pay.run.approve');
    expect(cleanStep(step('a', { permission: '' })).permission).toBeUndefined();
    expect(cleanStep(step('a', { stepType: 'FYI', permission: 'pay.run.approve' })).permission).toBeUndefined();
    expect(validateDesign([step('a', { permission: 'Pay Run' })], ctx).map((e) => e.code)).toContain('badPermission');
    expect(validateDesign([step('a', { permission: 'pay.run.approve' })], ctx)).toEqual([]);
    expect(effectivePermission(step('a'), 'att.leave.approve')).toBe('att.leave.approve');
    expect(effectivePermission(step('a', { permission: 'pay.run.approve' }), 'att.leave.approve')).toBe('pay.run.approve');
    expect(effectivePermission(step('a'), null)).toBeNull();
    expect(effectivePermission(step('a', { stepType: 'FYI' }), 'att.leave.approve')).toBeNull();
  });

  it('picks a step permission from the catalogue, shows it in the preview and saves it', async () => {
    let saved: Record<string, unknown> | undefined;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json(withPermission)),
      http.get(`${API}/core/permissions`, () => HttpResponse.json(catalogue)),
      http.post(`${API}/core/workflow-definitions/preview`, () =>
        HttpResponse.json({
          chain: [{ stepNo: 1, stepKey: 'lm', nameVi: 'Quản lý', nameEn: null, approvers: [USER_ID], via: 'RESOLVER', reason: null, allowReturn: true, stepType: 'SINGLE' }],
          userNames: { [USER_ID]: 'Nguyễn Quản Lý' },
          error: null,
        }),
      ),
      http.post(`${API}/core/workflow-definitions/drafts`, async ({ request }) => {
        saved = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(definition);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    const single: DefinitionView = { ...definition, versions: [{ ...definition.versions[0]!, steps: [step('lm', { nameVi: 'Quản lý' })] }] };
    renderPage(<DesignerDrawer open onClose={() => {}} definition={single} />);

    const drawer = await screen.findByRole('dialog');
    // empty = the process type's permission
    expect(await within(drawer).findByText(/Empty = the process type's \(att\.leave\.approve\)/)).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: /Preview/ }));
    expect(await within(drawer).findByText(/permission att\.leave\.approve/)).toBeInTheDocument();

    await user.click(within(drawer).getByLabelText('Approval permission'));
    await pickOption('pay.run.approve – Approve payroll', user);
    await user.click(within(drawer).getByRole('button', { name: /Preview/ }));
    expect(await within(drawer).findByText(/permission pay\.run\.approve/)).toBeInTheDocument();

    await user.click(within(drawer).getByRole('button', { name: 'Save draft' }));
    await waitFor(() => expect(saved).toBeDefined());
    expect(saved).toMatchObject({ steps: [{ stepKey: 'lm', permission: 'pay.run.approve' }] });
  }, 40_000);

  it('shows the effective permission of each step on the definition page', async () => {
    const own: DefinitionView = {
      ...definition,
      versions: [{ ...definition.versions[0]!, steps: [step('lm', { nameVi: 'Quản lý', permission: 'pay.run.approve' }), step('hr', { nameVi: 'HR' })] }],
    };
    server.use(
      http.get(`${API}/core/workflow-definitions/${DEFINITION}`, () => HttpResponse.json(own)),
      http.get(`${API}/core/process-types`, () => HttpResponse.json(withPermission)),
    );
    await changeLanguage('vi');
    renderPage(<DefinitionDetailPage definitionId={DEFINITION} />, { path: `/core/workflow-definitions/${DEFINITION}` });

    expect(await screen.findByText('pay.run.approve')).toBeInTheDocument();
    expect(await screen.findByText('att.leave.approve')).toBeInTheDocument();
    expect(screen.getByText(/theo loại quy trình/)).toBeInTheDocument();
    expect(screen.getAllByText('Quyền phê duyệt').length).toBeGreaterThan(0);
    await changeLanguage('en');
  }, 30_000);
});

// ---------------------------------------------------------------------------------------------- self-approval (CORE-P2-01/02)

describe('InstanceDetailPage (Tenant Owner self-approval)', () => {
  it('labels the self-approved step and its trail entry in both languages', async () => {
    const OWNER = USER_ID;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json(processTypes)),
      http.get(`${API}/core/workflow/instances/${INSTANCE}`, () =>
        HttpResponse.json({
          instanceId: INSTANCE,
          processTypeCode: 'att.LEAVE_REQUEST',
          ownerModule: 'att',
          requesterUserId: OWNER,
          status: 'APPROVED',
          outcome: 'APPROVED',
          currentStep: null,
          submittedAt: '2026-12-22T01:00:00Z',
          completedAt: '2026-12-22T01:00:00Z',
          summary: {},
          approverChain: [
            {
              stepNo: 1,
              stepKey: 'owner',
              nameVi: 'Chủ sở hữu',
              nameEn: 'Owner',
              approvers: [OWNER],
              via: 'SELF',
              reason: 'the requester is an approver: self-approval',
              allowReturn: false,
            },
          ],
          tasks: [],
          trail: [
            {
              occurredAt: '2026-12-22T01:00:00Z',
              action: 'SELF_APPROVE',
              actorType: 'USER',
              actorUserId: OWNER,
              actorName: 'Chủ Doanh Nghiệp',
              stepNo: 1,
              comment: 'Self-approved (Tenant Owner): the requester is an approver of step owner',
              attachmentIds: [],
              channel: 'API',
            },
          ],
          allowedActions: [],
          myPendingTaskId: null,
          userNames: { [OWNER]: 'Chủ Doanh Nghiệp' },
        }),
      ),
      http.get(`${API}/core/workflow/instances/${INSTANCE}/attachments`, () => HttpResponse.json([])),
    );
    await changeLanguage('en');
    const { unmount } = renderPage(<InstanceDetailPage instanceId={INSTANCE} />, { path: `/core/workflow/instances/${INSTANCE}` });
    expect((await screen.findAllByText('Self-approved (Tenant Owner)')).length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText('the requester is an approver: self-approval')).toBeInTheDocument();
    unmount();

    await changeLanguage('vi');
    renderPage(<InstanceDetailPage instanceId={INSTANCE} />, { path: `/core/workflow/instances/${INSTANCE}` });
    expect((await screen.findAllByText('Tự duyệt (Tenant Owner)')).length).toBeGreaterThanOrEqual(2);
    await changeLanguage('en');
  }, 30_000);
});
