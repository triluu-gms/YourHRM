import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import type { ComplianceRow, SessionView } from './api';
import { TrainingCompliancePage } from './TrainingCompliancePage';
import { MyTrainingPage } from './MyTrainingPage';

const SESSION = '018f0000-0000-7000-8000-0000000000b1';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: [...meFixture.permissions, ...codes.map((code) => ({ code, scopes: scope }))] });

const session: SessionView = {
  id: SESSION,
  courseId: '018f0000-0000-7000-8000-0000000000b2',
  courseCode: 'ATVSLD',
  courseName: 'Occupational safety',
  code: 'ATVSLD-01',
  title: 'Safety class Q1',
  startDate: '2027-01-10',
  endDate: '2027-01-11',
  totalHours: 16,
  capacity: 20,
  enrolled: 3,
  currencyCode: 'VND',
  enrolmentMode: 'SELF_ENROL',
  status: 'OPEN',
  version: 1,
};

describe('training', () => {
  it('lists the mandatory training compliance', async () => {
    const row: ComplianceRow = {
      employmentId: '018f0000-0000-7000-8000-0000000000b3',
      employeeNo: 'NV0007',
      employeeName: 'Trần Thị Bình',
      requirementCode: 'SAFETY',
      requirementName: 'Annual safety training',
      courseCode: 'ATVSLD',
      lastCompleted: null,
      validUntil: null,
      status: 'MISSING',
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.TRAINING_VIEW))),
      http.get(`${API}/people/training-compliance`, () => HttpResponse.json([row])),
    );
    await changeLanguage('en');
    renderPage(<TrainingCompliancePage />);
    expect(await screen.findByText('SAFETY – Annual safety training')).toBeInTheDocument();
    expect(screen.getByText('Missing')).toBeInTheDocument();
  });

  it('enrols me in an open class', async () => {
    let enrolled = false;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me())),
      http.get(`${API}/people/me/training-sessions`, () => HttpResponse.json([{ session, myStatus: null }])),
      http.get(`${API}/people/me/training-enrolments`, () => HttpResponse.json([])),
      http.get(`${API}/people/me/training-bonds`, () => HttpResponse.json([])),
      http.post(`${API}/people/me/training-sessions/${SESSION}/enrol`, () => {
        enrolled = true;
        return HttpResponse.json({
          id: '018f0000-0000-7000-8000-0000000000b4',
          sessionId: SESSION,
          sessionCode: session.code,
          sessionTitle: session.title,
          status: 'REQUESTED',
          startDate: session.startDate,
          endDate: session.endDate,
          version: 0,
        });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<MyTrainingPage />);
    expect(await screen.findByText('Safety class Q1')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Enrol' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(enrolled).toBe(true));
    expect(await screen.findByText('Enrolment sent')).toBeInTheDocument();
  });
});
