import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { meFixture } from '@/test/fixtures';
import { changeLanguage } from '@/shared/i18n';
import { RecruitmentPermissions as P } from '../../permissions';
import './i18n';
import type { AnonymiseResult, PrivacyLeftovers } from './api';
import { CandidatePrivacyPage } from './CandidatePrivacyPage';

const CAND = '018f0000-0000-7000-8000-00000000c001';
const INTERVIEW = '018f0000-0000-7000-8000-00000000e001';

function meWithRec(...codes: string[]) {
  const me = {
    ...meFixture,
    permissions: codes.map((code) => ({
      code,
      scopes: [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' }],
    })),
  };
  server.use(http.get(`${API}/core/me`, () => HttpResponse.json(me)));
}

const event = {
  interviewId: INTERVIEW,
  provider: 'google',
  externalEventId: 'g-evt-123',
  scheduledStartAt: '2026-12-26T02:00:00Z',
  scheduledEndAt: '2026-12-26T03:00:00Z',
  interviewStatus: 'SCHEDULED',
};

describe('candidate privacy: items left for the DPO (D-rec-r2-dev2-05)', () => {
  it('anonymises a candidate and lists the external calendar events next to the documents', async () => {
    meWithRec(P.PRIVACY_VIEW, P.PRIVACY_UPDATE, P.LEGAL_HOLD_UPDATE);
    let anonymised: string | undefined;
    const result: AnonymiseResult = {
      status: 'DONE',
      cleared: ['rec.candidate'],
      retained: ['core.document x2 (no delete API in Core document service yet)', 'external calendar event x1'],
      calendarEvents: [event],
    };
    server.use(
      http.get(`${API}/recruitment/legal-holds`, () => HttpResponse.json([])),
      http.post(`${API}/recruitment/candidates/:id/anonymise`, ({ params }) => {
        anonymised = params.id as string;
        return HttpResponse.json(result);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<CandidatePrivacyPage />, { path: '/recruitment/candidate-privacy' });

    await user.type(await screen.findByLabelText('Candidate id', { selector: 'input[aria-label]' }), CAND);
    await user.click(screen.getByRole('button', { name: 'Anonymise this candidate' }));
    await user.click(await screen.findByRole('button', { name: /confirm/i }));
    await waitFor(() => expect(anonymised).toBe(CAND));

    expect(await screen.findByText('Candidate anonymised. The items below are not removed yet.')).toBeInTheDocument();
    expect(screen.getByText(/core\.document x2/)).toBeInTheDocument();
    expect(screen.getByText(/1 calendar events in Google/)).toBeInTheDocument();
    const row = screen.getByText('g-evt-123').closest('tr')!;
    expect(within(row).getByText('Google Calendar')).toBeInTheDocument();
    expect(within(row).getByText(INTERVIEW)).toBeInTheDocument();
    expect(within(row).getByText('SCHEDULED')).toBeInTheDocument();
  }, 30_000);

  it('looks up an anonymised candidate without external events (vi)', async () => {
    meWithRec(P.PRIVACY_VIEW);
    const leftovers: PrivacyLeftovers = { candidateId: CAND, candidateStatus: 'ANONYMISED', documents: 0, calendarEvents: [] };
    server.use(
      http.get(`${API}/recruitment/legal-holds`, () => HttpResponse.json([])),
      http.get(`${API}/recruitment/candidates/:id/privacy/leftovers`, () => HttpResponse.json(leftovers)),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<CandidatePrivacyPage />, { path: '/recruitment/candidate-privacy' });

    await user.type(await screen.findByLabelText('Mã ứng viên', { selector: 'input[aria-label]' }), CAND);
    expect(screen.queryByRole('button', { name: 'Ẩn danh hóa ứng viên này' })).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Xem mục còn lại' }));

    expect(await screen.findByText('Không có sự kiện lịch bên ngoài.')).toBeInTheDocument();
    expect(screen.getByText(/File trong kho tài liệu: 0/)).toBeInTheDocument();
    expect(screen.queryByRole('table', { name: /Mã sự kiện/ })).not.toBeInTheDocument();
    expect(screen.queryByText('Mã sự kiện')).not.toBeInTheDocument();
  }, 30_000);
});
