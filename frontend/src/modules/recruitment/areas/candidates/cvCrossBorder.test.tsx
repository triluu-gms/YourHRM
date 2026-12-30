import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Setting } from '@/modules/core/areas/configuration/api';
import { SettingsPage } from '@/modules/core/areas/configuration/SettingsPage';
import { recruitmentRegistry } from '../../index';

const crossBorder: Setting = {
  key: 'rec.cv_parser_cross_border_opt_in',
  ownerModule: 'rec',
  valueType: 'BOOL',
  allowedValues: [],
  defaultValue: false,
  allowedLevels: ['TENANT'],
  effectiveDated: false,
  sensitive: false,
  descriptionVi: 'Cho phép phân tích CV bằng dịch vụ ở nước ngoài',
  descriptionEn: 'Allow CV parsing by a service outside Viet Nam',
  tenantValue: false,
  values: [],
};

describe('cross-border CV parser setting (REC-P2C-07)', () => {
  it('asks the admin to confirm the three legal conditions before switching it on', async () => {
    let put: unknown;
    server.use(
      http.get(`${API}/core/legal-entities`, () => HttpResponse.json([])),
      http.get(`${API}/core/locations`, () => HttpResponse.json([])),
      http.get(`${API}/core/settings`, () => HttpResponse.json([crossBorder])),
      http.get(`${API}/core/settings/:key`, () => HttpResponse.json(crossBorder)),
      http.put(`${API}/core/settings/:key`, async ({ request }) => {
        put = await request.json();
        return HttpResponse.json({ key: crossBorder.key, value: true, source: 'TENANT', valueId: 'v1', validFrom: '1900-01-01' });
      }),
    );
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<SettingsPage />, { path: '/core/settings', registry: recruitmentRegistry });
    await user.click(await screen.findByRole('button', { name: 'Cho phép phân tích CV bằng dịch vụ ở nước ngoài' }));
    const drawer = await screen.findByRole('dialog');
    const toggle = await within(drawer).findByRole('switch', {}, { timeout: 10_000 });
    expect(within(drawer).queryByText(/Hợp đồng xử lý dữ liệu/)).not.toBeInTheDocument();
    await user.click(toggle);
    expect(await within(drawer).findByText(/xác nhận công ty đã có/)).toBeInTheDocument();
    const [contract, assessment, notice] = [/Hợp đồng xử lý dữ liệu/, /Hồ sơ đánh giá tác động/, /Thông báo xử lý dữ liệu của trang tuyển dụng/].map(
      (n) => within(drawer).getByRole('checkbox', { name: n }),
    ) as [HTMLElement, HTMLElement, HTMLElement];
    const submit = within(drawer).getByRole('button', { name: 'Đặt giá trị' });
    await user.click(contract);
    await user.click(submit);
    expect((await within(drawer).findAllByText('Cần xác nhận mục này trước khi bật')).length).toBe(2);
    expect(put).toBeUndefined();
    await user.click(assessment);
    await user.click(notice);
    await user.click(submit);
    await waitFor(() => expect(put).toMatchObject({ level: 'TENANT', value: true }));
    expect(put).not.toHaveProperty('confirm');
  }, 30_000);
});
