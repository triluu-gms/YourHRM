import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { USER_ID } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { DocumentView, InstanceDetail, TaskItem } from './api';
import { TaskActionDrawer } from './TaskActionDrawer';
import { InstanceDetailPage } from './InstanceDetailPage';

const INSTANCE = '018f0000-0000-7000-8000-0000000007a1';
const TASK = '018f0000-0000-7000-8000-0000000007a2';
const REQUESTER = '018f0000-0000-7000-8000-0000000007a3';
const DOC = '018f0000-0000-7000-8000-0000000007b1';

const task: TaskItem = {
  taskId: TASK,
  instanceId: INSTANCE,
  processTypeCode: 'att.LEAVE_REQUEST',
  processNameVi: 'Đề nghị nghỉ phép',
  processNameEn: 'Leave request',
  stepNo: 1,
  stepKey: 'MANAGER',
  stepNameVi: 'Quản lý trực tiếp',
  requesterUserId: REQUESTER,
  requesterName: 'Trần Thị B',
  submittedAt: '2026-11-12T03:00:00Z',
  assignedAt: '2026-11-12T03:00:00Z',
  instanceStatus: 'IN_PROGRESS',
  summary: {},
};

const attachment = (status: DocumentView['status']): DocumentView => ({
  id: DOC,
  documentTypeCode: 'WORKFLOW_ATTACHMENT',
  ownerModule: 'core',
  ownerEntityType: 'core.workflow_instance',
  ownerEntityId: INSTANCE,
  legalEntityId: null,
  title: 'giay-kham.pdf',
  confidentiality: 'CONFIDENTIAL',
  retentionClass: 'WORKFLOW_RECORDS',
  status,
  currentVersionNo: status === 'ACTIVE' ? 1 : 0,
  versions: [
    {
      versionNo: 1,
      fileName: 'giay-kham.pdf',
      mediaType: 'application/pdf',
      sizeBytes: 2048,
      sha256: 'x',
      source: 'UPLOAD',
      scanStatus: status === 'ACTIVE' ? 'CLEAN' : 'PENDING',
      createdAt: '2026-11-12T03:00:00Z',
    },
  ],
});

const detail: InstanceDetail = {
  instanceId: INSTANCE,
  processTypeCode: 'att.LEAVE_REQUEST',
  ownerModule: 'att',
  subjectType: null,
  subjectId: null,
  requesterUserId: REQUESTER,
  onBehalfOfUserId: null,
  legalEntityId: null,
  orgUnitId: null,
  status: 'APPROVED',
  outcome: 'APPROVED',
  currentStep: null,
  submittedAt: '2026-11-12T03:00:00Z',
  completedAt: '2026-11-12T05:00:00Z',
  summary: {},
  approverChain: [],
  tasks: [],
  trail: [
    {
      occurredAt: '2026-11-12T04:00:00Z',
      action: 'APPROVE',
      actorType: 'USER',
      actorUserId: USER_ID,
      actorName: 'Nguyễn Quản Lý',
      onBehalfOfUserId: null,
      stepNo: 1,
      fromStatus: 'IN_PROGRESS',
      toStatus: 'IN_PROGRESS',
      comment: 'Đồng ý',
      attachmentIds: [DOC],
      channel: 'WEB',
      clientIp: null,
      userAgent: null,
    },
  ],
  allowedActions: [],
  myPendingTaskId: null,
  userNames: { [REQUESTER]: 'Trần Thị B', [USER_ID]: 'Nguyễn Quản Lý' },
};

describe('TaskActionDrawer attachments (BR-CORE-054)', () => {
  it('uploads a file to the request and cites it in the decision', async () => {
    let acted: unknown;
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json([])),
      http.get(`${API}/core/workflow/instances/${INSTANCE}`, () =>
        HttpResponse.json({ ...detail, status: 'IN_PROGRESS', allowedActions: ['APPROVE', 'REJECT'], myPendingTaskId: TASK }),
      ),
      http.post(`${API}/core/workflow/instances/${INSTANCE}/attachments`, () =>
        HttpResponse.json(attachment('PENDING_SCAN'), { status: 201 }),
      ),
      http.post(`${API}/core/workflow/tasks/${TASK}/actions`, async ({ request }) => {
        acted = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TaskActionDrawer task={task} open onClose={() => undefined} />);

    const drawer = await screen.findByRole('dialog');
    expect(within(drawer).getByText(/Up to 10 files/)).toBeInTheDocument();
    const file = new File(['%PDF-1.4'], 'giay-kham.pdf', { type: 'application/pdf' });
    await user.upload(drawer.querySelector('input[type="file"]') as HTMLInputElement, file);
    expect(await within(drawer).findByText('giay-kham.pdf')).toBeInTheDocument();
    expect(within(drawer).getByText('Virus scan pending')).toBeInTheDocument();

    await user.click(within(drawer).getByRole('radio', { name: 'Approve' }).closest('label')!);
    await user.click(within(drawer).getByRole('button', { name: 'Execute' }));
    await waitFor(() => expect(acted).toBeDefined());
    expect(acted).toEqual({ action: 'APPROVE', comment: null, returnTo: null, forwardTo: null, attachmentIds: [DOC] });
  }, 30_000);

  it('shows the server refusal of a file without citing it', async () => {
    server.use(
      http.get(`${API}/core/process-types`, () => HttpResponse.json([])),
      http.get(`${API}/core/workflow/instances/${INSTANCE}`, () =>
        HttpResponse.json({ ...detail, status: 'IN_PROGRESS', allowedActions: ['APPROVE', 'REJECT'], myPendingTaskId: TASK }),
      ),
      http.post(`${API}/core/workflow/instances/${INSTANCE}/attachments`, () =>
        problem(422, 'file-too-large', 'The file exceeds 20971520 bytes'),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TaskActionDrawer task={task} open onClose={() => undefined} />);

    const drawer = await screen.findByRole('dialog');
    const file = new File(['x'], 'big.pdf', { type: 'application/pdf' });
    await user.upload(drawer.querySelector('input[type="file"]') as HTMLInputElement, file);
    expect(await screen.findByText('The file is larger than allowed.')).toBeInTheDocument();
    expect(within(drawer).queryByText('big.pdf')).not.toBeInTheDocument();
  }, 30_000);
});

describe('InstanceDetailPage print and files (BR-CORE-061 / 054)', () => {
  it('downloads the approval trail PDF and opens a cited file', async () => {
    let printed = false;
    let linked = false;
    const createObjectURL = URL.createObjectURL;
    const revokeObjectURL = URL.revokeObjectURL;
    URL.createObjectURL = () => 'blob:trail';
    URL.revokeObjectURL = () => undefined;
    const open = window.open;
    window.open = () => null;
    try {
      server.use(
        http.get(`${API}/core/process-types`, () => HttpResponse.json([])),
        http.get(`${API}/core/workflow/instances/${INSTANCE}`, () => HttpResponse.json(detail)),
        http.get(`${API}/core/workflow/instances/${INSTANCE}/attachments`, () =>
          HttpResponse.json([attachment('ACTIVE')]),
        ),
        http.post(`${API}/core/workflow/instances/${INSTANCE}/attachments/${DOC}/download-link`, () => {
          linked = true;
          return HttpResponse.json({ url: 'http://localhost/f.pdf', expiresAt: '2026-11-12T05:15:00Z', fileName: 'giay-kham.pdf' });
        }),
        http.get(`${API}/core/workflow/instances/${INSTANCE}/trail/pdf`, () => {
          printed = true;
          return new HttpResponse(new Uint8Array([0x25, 0x50, 0x44, 0x46]), {
            headers: { 'Content-Type': 'application/pdf', 'Content-Disposition': 'attachment; filename="vet.pdf"' },
          });
        }),
      );
      await changeLanguage('en');
      const user = userEvent.setup();
      renderPage(<InstanceDetailPage instanceId={INSTANCE} />, { path: `/core/workflow/instances/${INSTANCE}` });

      await user.click(await screen.findByRole('button', { name: /Print approval trail/ }));
      await waitFor(() => expect(printed).toBe(true));

      const trail = screen.getByTestId('trail-entry');
      await user.click(await within(trail).findByRole('button', { name: 'giay-kham.pdf' }));
      await waitFor(() => expect(linked).toBe(true));
    } finally {
      URL.createObjectURL = createObjectURL;
      URL.revokeObjectURL = revokeObjectURL;
      window.open = open;
    }
  }, 30_000);
});
