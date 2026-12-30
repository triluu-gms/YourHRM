import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { meFixture } from '@/test/fixtures';
import { PeoplePermissions as P } from '../../permissions';
import type { BondView, EnrolmentView, SessionView } from './api';
import { TrainingCoursesPage } from './TrainingCoursesPage';
import { TrainingSessionDetailPage } from './TrainingSessionDetailPage';
import { bondActions, TrainingBondsPage } from './TrainingBondsPage';

const SESSION = '018f0000-0000-7000-8000-0000000000d1';
const ENROLMENT = '018f0000-0000-7000-8000-0000000000d2';
const BOND = '018f0000-0000-7000-8000-0000000000d3';
const scope = [{ scopeType: 'TENANT' as const, scopeIds: [], includeSubtree: true, fieldMaskLevel: 'NONE' as const }];
const me = (...codes: string[]) => ({ ...meFixture, permissions: codes.map((code) => ({ code, scopes: scope })) });

const session: SessionView = {
  id: SESSION,
  courseId: '018f0000-0000-7000-8000-0000000000d4',
  courseCode: 'ATVSLD',
  courseName: 'Occupational safety',
  code: 'ATVSLD-01',
  title: 'Safety class Q1',
  startDate: '2027-01-10',
  endDate: '2027-01-11',
  totalHours: 16,
  capacity: 20,
  enrolled: 1,
  currencyCode: 'VND',
  enrolmentMode: 'BOTH',
  minAttendancePct: 80,
  status: 'IN_PROGRESS',
  version: 3,
};

const enrolment: EnrolmentView = {
  id: ENROLMENT,
  sessionId: SESSION,
  sessionCode: 'ATVSLD-01',
  sessionTitle: 'Safety class Q1',
  employeeNo: 'NV0007',
  employeeName: 'Trần Thị Bình',
  source: 'NOMINATION',
  status: 'ENROLLED',
  attendancePct: 50,
  startDate: '2027-01-10',
  endDate: '2027-01-11',
  version: 1,
};

describe('training p2c screens', () => {
  it('creates a course in the catalogue', async () => {
    let body: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.TRAINING_VIEW, P.TRAINING_UPDATE))),
      http.get(`${API}/people/training-courses`, () => HttpResponse.json([])),
      http.post(`${API}/people/training-courses`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ id: 'c', ...(body as object), version: 0 }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TrainingCoursesPage />);
    await user.click(await screen.findByRole('button', { name: 'New course' }));
    const drawer = await screen.findByRole('dialog');
    await user.type(within(drawer).getByLabelText('Course code'), 'EXCEL');
    await user.type(within(drawer).getByLabelText('Course name'), 'Excel basics');
    await user.type(within(drawer).getByLabelText('Duration (hours)'), '8');
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(body).toEqual({
        code: 'EXCEL',
        name: 'Excel basics',
        category: null,
        deliveryMode: 'INTERNAL',
        provider: null,
        durationHours: 8,
        defaultCostAmount: null,
        currencyCode: 'VND',
        validityMonths: null,
        issuesCertificate: false,
        certificateTypeCode: null,
        safetyTraining: false,
        safetyGroupCode: null,
        description: null,
        active: true,
        version: null,
      }),
    );
  });

  it('records the results of a running class and completes it', async () => {
    let results: unknown = null;
    let completed: unknown = null;
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.TRAINING_VIEW, P.TRAINING_UPDATE))),
      http.get(`${API}/people/training-sessions/${SESSION}`, () => HttpResponse.json(session)),
      http.get(`${API}/people/training-sessions/${SESSION}/enrolments`, () => HttpResponse.json([enrolment])),
      http.put(`${API}/people/training-sessions/${SESSION}/results`, async ({ request }) => {
        results = await request.json();
        return HttpResponse.json([{ ...enrolment, resultCode: 'PASS' }]);
      }),
      http.post(`${API}/people/training-sessions/${SESSION}/complete`, async ({ request }) => {
        completed = await request.json();
        return HttpResponse.json({ session: { ...session, status: 'COMPLETED' }, passed: 1, failed: 0, certificates: 1 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TrainingSessionDetailPage sessionId={SESSION} />);
    expect(await screen.findByText('Trần Thị Bình')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Record results' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('combobox', { name: 'Result NV0007' }));
    await user.click(await screen.findByTitle('Pass'));
    await user.type(within(modal).getByRole('spinbutton', { name: 'Score NV0007' }), '9');
    await user.click(within(modal).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(results).toEqual([{ enrolmentId: ENROLMENT, resultCode: 'PASS', score: 9, note: null }]));

    await user.click(screen.getByRole('button', { name: 'Complete class' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(completed).toEqual({ version: 3 }));
    expect(await screen.findByText('Class completed: 1 passed, 0 failed, 1 certificate(s)')).toBeInTheDocument();
  });

  it('offers the bond actions of each status', () => {
    expect(bondActions('DRAFT')).toEqual(['sign', 'cancel']);
    expect(bondActions('REFUND_REVIEW')).toEqual(['request', 'waive']);
    expect(bondActions('WAIVED')).toEqual([]);
  });

  it('waives a refund under review with a reason', async () => {
    let body: unknown = null;
    const bond: BondView = {
      id: BOND,
      employeeNo: 'NV0007',
      employeeName: 'Trần Thị Bình',
      title: 'Safety class Q1',
      trainingCostAmount: 12_000_000,
      currencyCode: 'VND',
      commitmentStart: '2027-01-12',
      commitmentEnd: '2028-01-11',
      refundMethod: 'PRO_RATA',
      status: 'REFUND_REVIEW',
      refundAmount: 6_000_000,
      version: 2,
    };
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(me(P.TRAINING_VIEW, P.TRAINING_BOND_UPDATE))),
      http.get(`${API}/people/training-bonds`, () => HttpResponse.json([bond])),
      http.post(`${API}/people/training-bonds/${BOND}/waive`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...bond, status: 'WAIVED' });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<TrainingBondsPage />);
    expect(await screen.findByText('Refund under review')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'More' }));
    await user.click(await screen.findByText('Waive refund'));
    const modal = await screen.findByRole('dialog');
    await user.type(within(modal).getByLabelText('Waiver reason'), 'Employer-initiated restructuring');
    await user.click(within(modal).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(body).toEqual({ reason: 'Employer-initiated restructuring', version: 2 }));
  });
});
