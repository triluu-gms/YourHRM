import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { PlatformRoles as R } from '../../../menu';
import { OPERATOR_ID, OTHER_OPERATOR, operatorWith } from '../shared/testing';
import type { TemplateRow } from './api';
import { TemplatesPage } from './TemplatesPage';
import { TemplateDetailPage } from './TemplateDetailPage';

const T1 = '018f0000-0000-7000-8000-00000000d001';

const row = (extra: Partial<TemplateRow> = {}): TemplateRow => ({
  id: T1,
  formCode: '05_KK',
  templateVersion: 'TT80-2021',
  ownerModule: 'pay',
  titleVi: 'Tờ khai khấu trừ thuế TNCN',
  titleEn: 'PIT withholding return',
  outputFormat: 'XML',
  validFrom: '2026-01-01',
  validTo: null,
  fields: [{ key: 'tax_code', labelVi: 'MST', labelEn: 'Tax code', section: 'HEADER', type: 'TEXT', required: true, maxLength: 14, pattern: '^[0-9-]+$', target: null }],
  xsd: '<xs:schema/>',
  legalReferences: [{ doc: '80/2021/TT-BTC' }],
  status: 'DRAFT',
  contentSha256: null,
  createdAt: '2026-12-01T02:00:00Z',
  createdBy: OTHER_OPERATOR,
  approvedAt: null,
  approvedBy: null,
  publishedAt: null,
  publishedBy: null,
  version: 0,
  ...extra,
});

beforeEach(async () => {
  await changeLanguage('en');
});

describe('TemplatesPage', () => {
  it('lists the templates, filters by form code and drafts a new one with its XSD', async () => {
    let body: Record<string, unknown> | undefined;
    const codes: (string | null)[] = [];
    server.use(
      operatorWith(R.LEGAL_AUTHOR),
      http.get(`${API}/platform/statutory-templates`, ({ request }) => {
        codes.push(new URL(request.url).searchParams.get('formCode'));
        return HttpResponse.json([row()]);
      }),
      http.post(`${API}/platform/statutory-templates`, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json(row({ id: 'new' }), { status: 201 });
      }),
    );
    const user = userEvent.setup();
    renderPage(<TemplatesPage />);
    expect(await screen.findByText('PIT withholding return')).toBeInTheDocument();
    expect(screen.getByText('Payroll')).toBeInTheDocument();
    await user.type(screen.getByPlaceholderText('Form code'), 'd02{Enter}');
    await waitFor(() => expect(codes).toContain('D02'));

    await user.click(screen.getByRole('button', { name: /New draft template/ }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Form code'), 'd02_lt');
    await user.type(within(drawer).getByLabelText('Template version'), 'QD595');
    await user.type(within(drawer).getByLabelText('Title (Vietnamese)'), 'Danh sách lao động');
    await user.type(within(drawer).getByLabelText('Title (English)'), 'Labour list');
    await user.type(within(drawer).getByLabelText('Valid from'), '01/01/2027{Enter}');
    const file = new File(['<xs:schema id="d02"/>'], 'd02.xsd', { type: 'text/xml' });
    const input = drawer.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, file);
    expect(await within(drawer).findByText(/XSD loaded/)).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toMatchObject({ formCode: 'D02_LT', templateVersion: 'QD595', ownerModule: 'pay', outputFormat: 'XML', validFrom: '2027-01-01', xsd: '<xs:schema id="d02"/>', fields: [] }),
    );
  });

  it('hides drafting from an operator who is not an author', async () => {
    server.use(operatorWith(R.LEGAL_PUBLISHER), http.get(`${API}/platform/statutory-templates`, () => HttpResponse.json([row()])));
    renderPage(<TemplatesPage />);
    expect(await screen.findByText('05_KK')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /New draft template/ })).not.toBeInTheDocument();
  });
});

describe('TemplateDetailPage', () => {
  it('lets another approver approve a draft but not its author', async () => {
    let approved = false;
    server.use(
      operatorWith(R.LEGAL_APPROVER),
      http.get(`${API}/platform/statutory-templates/${T1}`, () => HttpResponse.json(row({ createdBy: OPERATOR_ID }))),
    );
    const { unmount } = renderPage(<TemplateDetailPage templateId={T1} />);
    expect(await screen.findByText('tax_code')).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Approve' })).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    unmount();

    server.use(
      http.get(`${API}/platform/statutory-templates/${T1}`, () => HttpResponse.json(row())),
      http.post(`${API}/platform/statutory-templates/${T1}/approve`, () => {
        approved = true;
        return HttpResponse.json(row({ status: 'APPROVED', approvedAt: '2026-12-02T02:00:00Z' }));
      }),
    );
    const user = userEvent.setup();
    renderPage(<TemplateDetailPage templateId={T1} />);
    await user.click(await screen.findByRole('button', { name: 'Approve' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(approved).toBe(true));
    expect(await screen.findByText('Approved')).toBeInTheDocument();
  });

  it('publishes an approved template and withdraws a published one', async () => {
    let current = row({ status: 'APPROVED' });
    server.use(
      operatorWith(R.LEGAL_PUBLISHER),
      http.get(`${API}/platform/statutory-templates/${T1}`, () => HttpResponse.json(current)),
      http.post(`${API}/platform/statutory-templates/${T1}/publish`, () => {
        current = row({ status: 'PUBLISHED', publishedAt: '2026-12-03T02:00:00Z' });
        return HttpResponse.json({ template: current, closed: ['old'], superseded: [] });
      }),
      http.post(`${API}/platform/statutory-templates/${T1}/withdraw`, () => HttpResponse.json(row({ status: 'WITHDRAWN' }))),
    );
    const user = userEvent.setup();
    renderPage(<TemplateDetailPage templateId={T1} />);
    await user.click(await screen.findByRole('button', { name: 'Publish' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('1 earlier versions closed, 0 superseded.')).toBeInTheDocument();
    await user.click(await screen.findByRole('button', { name: 'Withdraw' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Withdrawn')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument();
  });
});
