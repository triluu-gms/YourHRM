import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meWith } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { AttendancePermissions as P } from '../../permissions';
import { PunchLayoutsPage } from './PunchLayoutsPage';
import { parseValues, type PunchLayoutView } from './layoutsApi';

const L1 = '018f0000-0000-7000-8000-0000000000b1';

const layout: PunchLayoutView = {
  id: L1,
  code: 'LEGACY',
  nameVi: 'Máy cũ',
  headerRow: 2,
  columns: { enrol_id: 'Mã CC', date_time: 'Thời gian' },
  dateTimePattern: 'dd/MM/yyyy HH:mm',
  directionIn: ['Vào'],
  directionOut: ['Ra'],
  status: 'ACTIVE',
  version: 1,
};

describe('PunchLayoutsPage (P2C US-ATT-017)', () => {
  it('parses direction values', () => {
    expect(parseValues(' Vào, 0;IN \n')).toEqual(['Vào', '0', 'IN']);
    expect(parseValues(undefined)).toEqual([]);
  });

  it('creates a layout with only the mapped columns', async () => {
    let body: unknown;
    server.use(
      http.get(`${API}/attendance/punch-layouts`, () => HttpResponse.json([layout])),
      http.post(`${API}/attendance/punch-layouts`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json({ ...layout, id: 'n', code: 'NEW' }, { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PunchLayoutsPage />);
    expect(await screen.findByText('Máy cũ')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Add layout/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('Code'), 'NEW');
    await user.type(within(dialog).getByLabelText('Name'), 'Máy mới');
    await user.type(within(dialog).getByLabelText('Employee no.'), 'Mã NV');
    await user.type(within(dialog).getByLabelText('Date'), 'Ngày');
    await user.type(within(dialog).getByLabelText('Time'), 'Giờ');
    await user.type(within(dialog).getByLabelText('Values for In'), 'I, 0');
    await user.click(within(dialog).getByRole('button', { name: /Save/ }));
    await waitFor(() =>
      expect(body).toMatchObject({
        code: 'NEW',
        nameVi: 'Máy mới',
        headerRow: 1,
        columns: { employee_no: 'Mã NV', punch_date: 'Ngày', punch_time: 'Giờ' },
        directionIn: ['I', '0'],
        directionOut: [],
        status: 'ACTIVE',
      }),
    );
  }, 30_000);

  it('previews a file and shows the converted rows and errors', async () => {
    server.use(
      http.get(`${API}/attendance/punch-layouts`, () => HttpResponse.json([layout])),
      http.post(`${API}/attendance/punch-layouts/${L1}/preview`, () =>
        HttpResponse.json({
          layoutId: L1,
          convertedRows: 1,
          sample: [{ sourceRow: 3, enrolId: '101', date: '2026-12-01', time: '08:00:00', direction: 'IN' }],
          errors: [{ row: 4, field: 'date_time', code: 'invalid-date-time' }],
          unmappedHeaders: ['Ghi chú'],
          targetImportType: 'ATT_PUNCH_EXCEL',
        }),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<PunchLayoutsPage />);
    await user.click(await screen.findByRole('button', { name: /Convert file/ }));
    const dialog = await screen.findByRole('dialog');
    await user.upload(within(dialog).getByLabelText('Punch file'), new File(['x'], 'cc.csv', { type: 'text/csv' }));
    await user.click(within(dialog).getByRole('button', { name: 'Preview' }));
    expect(await within(dialog).findByText('1 valid row')).toBeInTheDocument();
    expect(within(dialog).getByText('1 row error')).toBeInTheDocument();
    expect(within(dialog).getByText('Row 4, date_time: invalid-date-time')).toBeInTheDocument();
    expect(within(dialog).getByText(/Ghi chú/)).toBeInTheDocument();
  }, 30_000);

  it('hides add and edit without att.device.update', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith(P.PUNCH_IMPORT))),
      http.get(`${API}/attendance/punch-layouts`, () => HttpResponse.json([layout])),
    );
    await changeLanguage('en');
    renderPage(<PunchLayoutsPage />);
    expect(await screen.findByText('Máy cũ')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Add layout/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Convert file/ })).toBeInTheDocument();
  }, 30_000);
});
