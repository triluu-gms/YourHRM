import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { EmployeeName } from './EmployeeName';

const A = '018f0000-0000-7000-8000-00000000a001';
const B = '018f0000-0000-7000-8000-00000000b002';
const HIDDEN = '018f0000-0000-7000-8000-00000000c003';

describe('EmployeeName', () => {
  it('looks ids up in one batch and never shows an id', async () => {
    const calls: string[][] = [];
    server.use(
      http.get(`${API}/people/employees`, ({ request }) => {
        const ids = new URL(request.url).searchParams.getAll('ids');
        calls.push(ids);
        const known = [
          { employmentId: A, employeeNo: 'NV00001', fullName: 'Trần Văn Hùng' },
          { employmentId: B, employeeNo: 'NV00002', fullName: 'Lê Thị Mai' },
        ];
        const items = known.filter((e) => ids.includes(e.employmentId));
        return HttpResponse.json({ items, total: items.length, page: 0, size: 200 });
      }),
    );
    await changeLanguage('vi');
    renderPage(
      <div>
        <span>
          <EmployeeName id={A} />
        </span>
        <span>
          <EmployeeName id={B} />
        </span>
        <span>
          <EmployeeName id={HIDDEN} />
        </span>
        <span>
          <EmployeeName id={A} employeeNo="NV00001" employeeName="Trần Văn Hùng" />
        </span>
      </div>,
    );
    expect(await screen.findByText('NV00002 – Lê Thị Mai')).toBeInTheDocument();
    expect(screen.getAllByText('NV00001 – Trần Văn Hùng')).toHaveLength(2);
    expect(screen.getByText('Nhân viên ngoài phạm vi xem')).toBeInTheDocument();
    expect(calls).toHaveLength(1);
    expect(new Set(calls[0])).toEqual(new Set([A, B, HIDDEN]));
    expect(document.body.textContent).not.toMatch(/018f0000/);
  });
});
