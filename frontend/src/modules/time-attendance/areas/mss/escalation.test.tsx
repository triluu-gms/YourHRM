import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { EscalationCard, type EscalationLogged } from './EscalationCard';

// Dev4 ta-p2: BR-ATT-084

const PERIOD = '018f0000-0000-7000-8000-0000000000d1';
const LE = '018f0000-0000-7000-8000-0000000000f1';
const A = `${API}/attendance`;

const logged: EscalationLogged[] = [
  {
    id: 'x1',
    periodId: PERIOD,
    subjectKind: 'LEAVE',
    subjectId: 's1',
    employmentId: 'e1',
    workflowInstanceId: 'w1',
    tasksMoved: 1,
    pendingSince: '2026-12-18T02:00:00Z',
    triggeredBy: 'JOB',
    createdAt: '2026-12-23T01:00:00Z',
  },
];

beforeEach(async () => {
  await changeLanguage('en');
});

describe('EscalationCard', () => {
  it('lists the escalated requests and runs the escalation for the legal entity', async () => {
    let body: unknown;
    server.use(
      http.get(`${A}/attendance-periods/${PERIOD}/escalations`, () => HttpResponse.json(logged)),
      http.post(`${A}/escalations/run`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json([
          { periodId: PERIOD, legalEntityId: LE, deadline: '2026-12-31', candidates: 2, escalated: 2, tasksMoved: 2, failures: [] },
        ]);
      }),
    );
    const user = userEvent.setup();
    renderPage(<EscalationCard periodId={PERIOD} legalEntityId={LE} />);
    expect(await screen.findByText('Escalations before the close')).toBeInTheDocument();
    expect(await screen.findByText('Leave')).toBeInTheDocument();
    expect(screen.getByText('JOB')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Escalate pending requests now' }));
    await waitFor(() => expect(body).toEqual({ legalEntityId: LE }));
  });

  it('shows the empty state in Vietnamese', async () => {
    server.use(http.get(`${A}/attendance-periods/${PERIOD}/escalations`, () => HttpResponse.json([])));
    await changeLanguage('vi');
    renderPage(<EscalationCard periodId={PERIOD} legalEntityId={LE} />);
    expect(await screen.findByText('Chưa có yêu cầu nào được leo thang trong kỳ này.')).toBeInTheDocument();
  });
});
