import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, OTHER_OPERATOR, operatorWith } from '../shared/testing';
import type { ReleaseView } from './api';
import { MasterDataPage } from './MasterDataPage';
import { MasterDataDetailPage } from './MasterDataDetailPage';

const M1 = '018f0000-0000-7000-8000-00000000e001';
const BASE = `${API}/platform/master-data/releases`;

const release = (extra: Partial<ReleaseView> = {}): ReleaseView => ({
  id: M1,
  releaseNo: null,
  title: 'Sáp nhập tỉnh 2025',
  effectiveDate: '2026-07-01',
  noticeVi: 'Thay đổi đơn vị hành chính',
  noticeEn: 'Administrative units change',
  status: 'DRAFT',
  createdBy: OTHER_OPERATOR,
  createdByName: 'Lan',
  createdAt: '2026-12-01T02:00:00Z',
  submittedAt: null,
  reviewedBy: null,
  reviewedAt: null,
  reviewNote: null,
  publishedBy: null,
  publishedAt: null,
  contentSha256: null,
  itemCounts: { ADMIN_UNIT: 34, BANK: 2 },
  lastError: null,
  lastAttemptAt: null,
  content: null,
  ...extra,
});

beforeEach(async () => {
  await changeLanguage('en');
});

describe('MasterDataPage', () => {
  it('lists the releases and drafts a new one', async () => {
    let body: Record<string, unknown> | undefined;
    server.use(
      operatorWith(R.MASTER_DATA_AUTHOR),
      http.get(BASE, () => HttpResponse.json([release(), release({ id: 'p', releaseNo: 7, title: 'Ngân hàng 2026', status: 'PUBLISHED' })])),
      http.post(BASE, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(release({ id: 'new' }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<MasterDataPage />);
    expect(await screen.findByText('Sáp nhập tỉnh 2025')).toBeInTheDocument();
    expect(screen.getByText('#7')).toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: /New release/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Title'), 'Quốc tịch 2027');
    await user.type(within(drawer).getByLabelText('Effective date'), '01/01/2027{Enter}');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(body).toMatchObject({ title: 'Quốc tịch 2027', effectiveDate: '2027-01-01', content: null }));
  });

  it('hides drafting from an approver', async () => {
    server.use(operatorWith(R.MASTER_DATA_APPROVER), http.get(BASE, () => HttpResponse.json([release()])));
    renderPage(<MasterDataPage />);
    expect(await screen.findByText('Sáp nhập tỉnh 2025')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New release/ })).not.toBeInTheDocument();
  });
});

describe('MasterDataDetailPage', () => {
  it('shows validation and diff, uploads the workbook and submits the draft', async () => {
    let uploaded: File | null = null;
    let submitted = false;
    server.use(
      operatorWith(R.MASTER_DATA_AUTHOR),
      http.get(`${BASE}/${M1}`, () => HttpResponse.json(release())),
      http.get(`${BASE}/${M1}/validation`, () => HttpResponse.json([{ dataset: 'BANK', key: 'VCB', code: 'duplicate-code', message: 'Bank VCB appears twice' }])),
      http.get(`${BASE}/${M1}/diff`, () => HttpResponse.json([{ dataset: 'ADMIN_UNIT', added: ['01', '79'], changed: { '48': ['nameVi'] }, unchanged: 30 }])),
      http.post(`${BASE}/${M1}/upload`, async ({ request }) => {
        uploaded = (await request.formData()).get('file') as File;
        return HttpResponse.json(release({ itemCounts: { ADMIN_UNIT: 40 } }));
      }),
      http.post(`${BASE}/${M1}/submit`, () => {
        submitted = true;
        return HttpResponse.json(release({ status: 'IN_REVIEW', submittedAt: '2026-12-02T02:00:00Z' }));
      }),
    );
    const user = userEvent.setup();
    const { container } = renderPage(<MasterDataDetailPage releaseId={M1} />);
    expect(await screen.findByText('Bank VCB appears twice')).toBeInTheDocument();
    expect(screen.getByText('1 issue to fix before review')).toBeInTheDocument();
    expect(screen.getByText('34')).toBeInTheDocument();

    await user.click(screen.getByRole('tab', { name: 'Difference to the current data' }));
    expect((await screen.findAllByText('Administrative units')).length).toBe(2);
    expect(screen.getByText('30')).toBeInTheDocument();

    const input = (await waitFor(() => container.querySelector('input[type="file"]'))) as HTMLInputElement;
    await user.upload(input, new File(['xlsx'], 'release.xlsx'));
    await waitFor(() => expect(uploaded).not.toBeNull());
    expect(await screen.findByText('40')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Submit for review' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(submitted).toBe(true));
    expect(await screen.findByText('In review')).toBeInTheDocument();
  });

  it('sends a release back with a note, and blocks the author from reviewing', async () => {
    let note: unknown;
    server.use(
      operatorWith(R.MASTER_DATA_APPROVER),
      http.get(`${BASE}/${M1}`, () => HttpResponse.json(release({ status: 'IN_REVIEW', createdBy: OPERATOR_ID }))),
      http.get(`${BASE}/${M1}/validation`, () => HttpResponse.json([])),
    );
    const { unmount } = renderPage(<MasterDataDetailPage releaseId={M1} />);
    expect(await screen.findByText('The release is valid.')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: /Upload Excel/ })).not.toBeInTheDocument();
    unmount();

    server.use(
      http.get(`${BASE}/${M1}`, () => HttpResponse.json(release({ status: 'IN_REVIEW' }))),
      http.post(`${BASE}/${M1}/return`, async ({ request }) => {
        note = await request.json();
        return HttpResponse.json(release({ status: 'DRAFT', reviewNote: 'Thiếu mã 79' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<MasterDataDetailPage releaseId={M1} />);
    await user.click(await screen.findByRole('button', { name: 'Send back' }));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Review note'), 'Thiếu mã 79');
    await user.click(within(modal).getByRole('button', { name: 'Send back' }));
    await waitFor(() => expect(note).toEqual({ note: 'Thiếu mã 79' }));
    expect(await screen.findByText('Review note', { selector: '.ant-alert-message' })).toBeInTheDocument();
  });

  it('shows a failed publication and offers a retry', async () => {
    server.use(
      operatorWith(R.MASTER_DATA_APPROVER),
      http.get(`${BASE}/${M1}`, () => HttpResponse.json(release({ status: 'APPROVED', lastError: 'Core store unavailable', lastAttemptAt: '2026-12-03T02:00:00Z' }))),
      http.get(`${BASE}/${M1}/validation`, () => HttpResponse.json([])),
    );
    renderPage(<MasterDataDetailPage releaseId={M1} />);
    expect(await screen.findByText('Core store unavailable')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Retry publication' })).toBeEnabled();
  });
});
