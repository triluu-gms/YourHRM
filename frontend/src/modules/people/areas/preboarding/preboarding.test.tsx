import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { InvitationView, PortalView } from './api';
import { PreboardingListPage } from './PreboardingListPage';
import { PreboardingPortalPage } from './PreboardingPortalPage';

const EMP = '018f0000-0000-7000-8000-0000000000e1';

const invitation: InvitationView = {
  id: '018f0000-0000-7000-8000-0000000000a1',
  employmentId: EMP,
  employeeNo: 'NV0001',
  employeeName: 'Nguyễn Văn An',
  hireDate: '2027-01-04',
  status: 'PREPARED',
  expiresAt: null,
  mandatoryItems: 7,
  settledMandatoryItems: 0,
  items: [],
  version: 0,
};

const portal = (over: Partial<PortalView> = {}): PortalView => ({
  session: 'p.session.1',
  employeeName: 'Nguyễn Văn An',
  hireDate: '2027-01-04',
  status: 'OPEN',
  expiresAt: null,
  items: [
    { code: 'MOBILE', kind: 'TEXT', mandatory: true, nameVi: 'Số điện thoại di động', nameEn: 'Mobile phone', value: null, hasDocument: false, status: 'PENDING', editable: true },
    { code: 'SI_NUMBER', kind: 'SENSITIVE', mandatory: false, nameVi: 'Mã số BHXH', nameEn: 'Social insurance number', valueLast4: '6789', hasDocument: false, status: 'SUBMITTED', editable: true },
  ],
  ...over,
});

describe('PreboardingListPage', () => {
  it('issues a link and shows it once', async () => {
    server.use(
      http.get(`${API}/people/preboarding`, () => HttpResponse.json([invitation])),
      http.post(`${API}/people/employments/${EMP}/preboarding/link`, () =>
        HttpResponse.json({ invitation: { ...invitation, status: 'OPEN' }, token: 'tok', portalPath: '/preboarding#tok' }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PreboardingListPage />);
    expect(await screen.findByText('NV0001 · Nguyễn Văn An')).toBeInTheDocument();
    expect(screen.getByText('Link not issued')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Issue link' }));
    expect(await screen.findByText(/\/preboarding#tok/)).toBeInTheDocument();
    expect(screen.getByText(/The link is shown once/)).toBeInTheDocument();
  });
});

describe('PreboardingPortalPage', () => {
  it('opens with the link, saves a value with the sliding session and masks P3 values', async () => {
    const tokens: string[] = [];
    server.use(
      http.post(`${API}/people/preboarding-portal/session`, async ({ request }) => {
        tokens.push(((await request.json()) as { token: string }).token);
        return HttpResponse.json(portal());
      }),
      http.post(`${API}/people/preboarding-portal/items/MOBILE`, async ({ request }) => {
        const body = (await request.json()) as { token: string; value: string };
        tokens.push(body.token);
        expect(body.value).toBe('0912345678');
        return HttpResponse.json(portal({ session: 'p.session.2' }));
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PreboardingPortalPage initialToken="link-token" />);
    expect(await screen.findByText(/Hello Nguyễn Văn An/)).toBeInTheDocument();
    expect(screen.getByPlaceholderText('••••6789')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Mobile phone'), '0912345678');
    await user.click(screen.getAllByRole('button', { name: 'Save' })[0]!);
    await waitFor(() => expect(tokens).toEqual(['link-token', 'p.session.1']));
  });

  it('explains an invalid link', async () => {
    server.use(
      http.post(`${API}/people/preboarding-portal/session`, () =>
        HttpResponse.json({ code: 'portal-link-invalid' }, { status: 401 }),
      ),
    );
    await changeLanguage('en');
    renderPage(<PreboardingPortalPage initialToken="bad" />);
    expect(await screen.findByText(/The link is invalid, expired or was revoked. Please contact HR./)).toBeInTheDocument();
  });
});
