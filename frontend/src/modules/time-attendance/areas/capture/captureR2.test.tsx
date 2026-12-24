// Dev2 ta-p2-r2: D-ta-dev2-04 (selfie without consent → REVIEW), D-ta-int-04 (WFH requires a check-in)
import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { CheckInView } from './api';
import { CheckInReviewPage } from './CheckInReviewPage';
import { CHECKLIST_CODES } from '../periods/api';
import { EXCEPTIONS } from '../timesheets/api';
import periodsEn from '../periods/i18n/en.json';
import periodsVi from '../periods/i18n/vi.json';
import timesheetsEn from '../timesheets/i18n/en.json';
import timesheetsVi from '../timesheets/i18n/vi.json';

const CAP = '018f0000-0000-7000-8000-0000000000c2';
const LE = '018f0000-0000-7000-8000-0000000000f1';

const held: CheckInView = {
  id: CAP,
  employmentId: '018f0000-0000-7000-8000-0000000000e1',
  channel: 'MOBILE',
  capturedAt: '2026-12-22T01:02:00Z',
  direction: 'IN',
  outcome: 'REVIEW',
  reasons: ['SELFIE_NO_CONSENT'],
  distanceM: null,
  mockLocation: false,
  integrityFlags: ['SELFIE_NOT_KEPT'],
  hasSelfie: false,
  reviewStatus: 'PENDING',
  sensitivePurged: false,
};

describe('Dev2 ta-p2-r2', () => {
  it('shows a check-in held because the employee has not consented to the required selfie', async () => {
    server.use(
      http.get(`${API}/core/legal-entities`, () => HttpResponse.json([{ id: LE, code: 'LE1', current: { legalNameVi: 'Công ty A' } }])),
      http.get(`${API}/core/locations`, () => HttpResponse.json([])),
      http.get(`${API}/core/org-units`, () => HttpResponse.json([])),
      http.get(`${API}/people/employees`, () => HttpResponse.json({ items: [], total: 0, page: 0, size: 200 })),
      http.get(`${API}/attendance/check-ins`, () => HttpResponse.json([held])),
    );
    await changeLanguage('vi');
    renderPage(<CheckInReviewPage />);
    expect(await screen.findByText('Bắt buộc selfie nhưng nhân viên chưa đồng ý lưu ảnh')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Chấp nhận/ })).toBeInTheDocument();
  });

  it('labels the WFH check-in exception and checklist item in both languages', () => {
    expect(EXCEPTIONS).toContain('WFH_MISSING_CHECKIN');
    expect(CHECKLIST_CODES).toContain('WFH_MISSING_CHECKIN');
    expect(timesheetsVi.exception.WFH_MISSING_CHECKIN).toBe('WFH chưa chấm công');
    expect(timesheetsEn.exception.WFH_MISSING_CHECKIN).toBe('WFH without check-in');
    expect(periodsVi.checklist.code.WFH_MISSING_CHECKIN).toBe('Ngày WFH thiếu chấm công web / mobile');
    expect(periodsEn.checklist.code.WFH_MISSING_CHECKIN).toBe('WFH days without a web / mobile check-in');
  });
});
