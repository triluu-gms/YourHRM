import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, problem, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { changedValues, CustomFieldValuesCard, toApiValue, type CustomFieldRecordValues } from './CustomFieldValuesCard';

const RECORD = '01900000-0000-7000-8000-0000000000d1';
const URL = `${API}/core/custom-field-values/core/location/${RECORD}`;

const data: CustomFieldRecordValues = {
  fields: [
    { code: 'site_area', labelVi: 'Diện tích', labelEn: 'Site area', dataType: 'NUMBER', required: false, sortOrder: 2 },
    { code: 'building', labelVi: 'Tòa nhà', labelEn: 'Building', dataType: 'TEXT', required: true, sortOrder: 1 },
    { code: 'permit_no', labelVi: 'Số giấy phép', labelEn: 'Permit no', dataType: 'TEXT', required: false, sortOrder: 3 },
  ],
  values: {
    building: { value: 'A1', display: 'A1', masked: false },
    permit_no: { value: null, display: '****1234', masked: true },
  },
};

describe('CustomFieldValuesCard (BR-CORE-086)', () => {
  it('converts form values and keeps only changed fields', () => {
    expect(toApiValue({ dataType: 'NUMBER' }, 12.5)).toBe('12.5');
    expect(toApiValue({ dataType: 'TEXT' }, '')).toBeNull();
    expect(changedValues(data.fields, { building: 'B2', site_area: undefined, permit_no: undefined }, data.values)).toEqual({
      building: 'B2',
    });
    expect(changedValues(data.fields, { building: '', permit_no: 'X9' }, data.values)).toEqual({ building: null, permit_no: 'X9' });
  });

  it('shows the values, masks what the user may not see and saves only the edited field', async () => {
    await changeLanguage('en');
    let body: Record<string, unknown> | undefined;
    server.use(
      http.get(URL, () => HttpResponse.json(data)),
      http.put(URL, async ({ request }) => {
        body = (await request.json()) as Record<string, unknown>;
        return HttpResponse.json({ ...data, values: { ...data.values, site_area: { value: 120, display: '120', masked: false } } });
      }),
    );
    const user = userEvent.setup();
    renderPage(<CustomFieldValuesCard schema="core" table="location" recordId={RECORD} />);

    expect(await screen.findByText('Building')).toBeInTheDocument();
    expect(screen.getByText('A1')).toBeInTheDocument();
    expect(screen.getByText('****1234')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Edit' }));
    const area = await screen.findByRole('spinbutton', { name: 'Site area' });
    await user.type(area, '120');
    const drawer = area.closest('.ant-drawer') as HTMLElement;
    await user.click(within(drawer).getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(body).toEqual({ site_area: '120' }));
    expect(await screen.findByText('120')).toBeInTheDocument();
  });

  it('renders nothing when the user may not read the record', async () => {
    server.use(http.get(URL, () => problem(403, 'forbidden')));
    const { container } = renderPage(<CustomFieldValuesCard schema="core" table="location" recordId={RECORD} />);
    await waitFor(() => expect(container.querySelector('.ant-card')).toBeNull());
    expect(screen.queryByText('Custom fields')).toBeNull();
  });
});
