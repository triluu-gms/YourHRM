// SAAS-P2C-12 / BR-SAAS-077: payslips on the PWA need a step-up; the app sends X-Yhrm-Client: pwa when installed
import { afterEach, describe, expect, it, vi } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { reauthenticate } from '@/shared/auth';
import { MyPayslipsPage } from './MyPayslipsPage';

vi.mock('@/shared/auth', async (importOriginal) => ({
  ...(await importOriginal<Record<string, unknown>>()),
  reauthenticate: vi.fn(),
}));

const E1 = '018f0000-0000-7000-8000-000000000ba1';
const original = window.matchMedia;

function standalone(on: boolean) {
  window.matchMedia = ((q: string) => ({
    matches: on && q.includes('standalone'),
    media: q,
    onchange: null,
    addListener: () => undefined,
    removeListener: () => undefined,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    dispatchEvent: () => false,
  })) as typeof window.matchMedia;
}

afterEach(() => {
  window.matchMedia = original;
  vi.mocked(reauthenticate).mockClear();
});

describe('MyPayslipsPage on the PWA', () => {
  it('asks for a step-up before listing payslips in the installed app, with the screenshot warning', async () => {
    standalone(true);
    const clients: (string | null)[] = [];
    server.use(
      http.get(`${API}/people/me/employments`, () =>
        HttpResponse.json([{ employment: { employmentId: E1, employeeNo: 'NV001', status: 'ACTIVE' }, assignments: [], contracts: [], decisions: [], salaryVisible: false }]),
      ),
      http.get(`${API}/payroll/payslips/ess`, ({ request }) => {
        clients.push(request.headers.get('X-Yhrm-Client'));
        return problem(403, 'step-up-required');
      }),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByText('Sign in again to view payslips')).toBeInTheDocument();
    expect(screen.getByText(/Do not take screenshots/)).toBeInTheDocument();
    expect(clients[0]).toBe('pwa');
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Sign in again/ }));
    expect(reauthenticate).toHaveBeenCalledWith(expect.any(String), { acr: 'step-up' });
  }, 30_000);

  it('sends no client header on the web and shows no screenshot warning', async () => {
    standalone(false);
    const clients: (string | null)[] = [];
    server.use(
      http.get(`${API}/people/me/employments`, () =>
        HttpResponse.json([{ employment: { employmentId: E1, employeeNo: 'NV001', status: 'ACTIVE' }, assignments: [], contracts: [], decisions: [], salaryVisible: false }]),
      ),
      http.get(`${API}/payroll/payslips/ess`, ({ request }) => {
        clients.push(request.headers.get('X-Yhrm-Client'));
        return HttpResponse.json([]);
      }),
      http.get(`${API}/payroll/payslips/ess/preference`, () => HttpResponse.json({ employmentId: E1, passwordSet: false, channel: 'EMAIL_PDF' })),
    );
    await changeLanguage('en');
    renderPage(<MyPayslipsPage />);
    expect(await screen.findByRole('table')).toBeInTheDocument();
    expect(clients[0]).toBeNull();
    expect(screen.queryByText(/Do not take screenshots/)).not.toBeInTheDocument();
  }, 30_000);
});
