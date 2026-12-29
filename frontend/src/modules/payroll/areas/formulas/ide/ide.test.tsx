import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { render, renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { Formula, FormulaVersion } from '../api';
import { FormulaDetailPage } from '../FormulaDetailPage';
import { tokenize } from './yflTokens';
import { YflCode } from './YflCode';
import { TrialResult } from './FormulaTrialDrawer';
import type { Compare, Trial } from './api';

const F1 = '018f0000-0000-7000-8000-0000000006a1';
const V1 = '018f0000-0000-7000-8000-0000000006b1';
const V2 = '018f0000-0000-7000-8000-0000000006b2';

const formula: Formula = { id: F1, code: 'F_ALW', name: 'Phụ cấp 1%', resultType: 'DECIMAL', status: 'ACTIVE', version: 1 };
const v1: FormulaVersion = {
  id: V1,
  formulaId: F1,
  versionNo: 1,
  validFrom: '2026-01-01',
  validTo: null,
  expression: 'ELEMENT("BASE_SALARY") * 0.01',
  expressionSha256: 'a'.repeat(64),
  languageVersion: '1.0',
  dependencies: ['ELEMENT:BASE_SALARY'],
  status: 'PUBLISHED',
  publishedAt: '2026-01-02T03:00:00Z',
  version: 2,
  diagnostics: [],
  usedBy: [],
};
const v2: FormulaVersion = { ...v1, id: V2, versionNo: 2, status: 'DRAFT', expression: 'ELEMENT("BASE_SALARY") * 0.01\n+ 100000', version: 0 };

describe('YFL highlighting (BR-PAY-006)', () => {
  it('tokenizes like the grammar and keeps the text', () => {
    const src = 'IF(ELEMENT("A ""x""") >= 1.5, TRUE, foo) & "s" @';
    const tokens = tokenize(src);
    expect(tokens.map((t) => t.text).join('')).toBe(src);
    expect(tokens.filter((t) => t.type !== 'space').map((t) => t.type)).toEqual([
      'function', 'punct', 'function', 'punct', 'string', 'punct', 'operator', 'number', 'punct', 'boolean', 'punct', 'identifier',
      'punct', 'operator', 'string', 'unknown',
    ]);
  });

  it('renders coloured spans', () => {
    render(<YflCode text={'ROUND(ELEMENT("X") * 2, 0)'} />);
    const code = screen.getByTestId('yfl-code');
    expect(code).toHaveTextContent('ROUND(ELEMENT("X") * 2, 0)');
    expect(code.querySelectorAll('.yfl-function')).toHaveLength(2);
    expect(code.querySelector('.yfl-string')).toHaveTextContent('"X"');
  });
});

describe('Formula trial and compare (BR-PAY-006)', () => {
  it('shows the result, the values read and the effect on components', async () => {
    await changeLanguage('en');
    const trial: Trial = {
      formulaId: F1,
      formulaCode: 'F_ALW',
      employmentId: 'e1',
      employeeNo: 'E-1',
      fullName: 'Nguyễn Văn Thử',
      periodStart: '2027-01-01',
      periodEnd: '2027-01-31',
      expression: 'ELEMENT("BASE_SALARY") * 0.02',
      ok: true,
      type: 'DECIMAL',
      errors: [],
      value: 400000,
      reads: [{ kind: 'ELEMENT', code: 'BASE_SALARY', value: 20000000 }],
      components: [{ code: 'ALW_F', name: 'Phụ cấp', before: 200000, after: 400000 }],
      before: { gross: 20200000, employeeInsurance: 0, employerInsurance: 0, taxableIncome: 0, familyDeduction: 0, assessable: 0, pit: 0, deductions: 0, net: 0 },
      after: { gross: 20400000, employeeInsurance: 0, employerInsurance: 0, taxableIncome: 0, familyDeduction: 0, assessable: 0, pit: 0, deductions: 0, net: 0 },
      lines: [],
      exceptions: [],
      notes: [],
    };
    render(<TrialResult result={trial} />);
    expect(screen.getByTestId('trial-value').textContent).toMatch(/400[.,]000/);
    expect(screen.getByText('Component')).toBeInTheDocument();
    expect(screen.getByText('BASE_SALARY')).toBeInTheDocument();
    expect(screen.getByText('ALW_F – Phụ cấp')).toBeInTheDocument();
    expect(screen.queryByTestId('trial-multi-segment')).toBeNull();
  });

  it('notes a period with several segments (PAY-P2-09)', async () => {
    await changeLanguage('vi');
    render(
      <TrialResult
        result={{
          formulaId: F1, formulaCode: 'F_ALW', employmentId: 'e1', employeeNo: 'E-1', fullName: 'A', periodStart: '2027-01-01',
          periodEnd: '2027-01-31', expression: '1', ok: true, errors: [], value: 1, reads: [], components: [], lines: [],
          exceptions: [], notes: [], segments: 2, multiSegment: true,
        }}
      />,
    );
    expect(screen.getByTestId('trial-multi-segment')).toHaveTextContent(
      'Kỳ lương của nhân viên có 2 đoạn (ví dụ đổi lương giữa kỳ). Giá trị trung gian lấy theo một đoạn; tổng gross/net là kết quả đầy đủ của kỳ.',
    );
  });

  it('lists diagnostics when the text does not compile', async () => {
    await changeLanguage('vi');
    render(
      <TrialResult
        result={{
          formulaId: F1, formulaCode: 'F_ALW', employmentId: 'e1', employeeNo: 'E-1', fullName: 'A', periodStart: '2027-01-01',
          periodEnd: '2027-01-31', expression: 'X *', ok: false, errors: [{ code: 'syntax', category: 'SYNTAX', line: 1, column: 3, length: 1, messageVi: 'Thiếu toán hạng', messageEn: 'Missing operand' }],
          reads: [], components: [], lines: [], exceptions: [], notes: [],
        }}
      />,
    );
    expect(screen.getByText('Công thức chưa hợp lệ, chưa tính được:')).toBeInTheDocument();
    expect(screen.getByTestId('trial-errors')).toHaveTextContent('1:3 – Thiếu toán hạng');
  });

  it('compares two versions from the detail page', async () => {
    let asked: URL | undefined;
    const diff: Compare = {
      formulaId: F1, fromVersionId: V1, fromVersionNo: 1, toVersionId: V2, toVersionNo: 2, added: 1, removed: 0, identical: false,
      lines: [{ op: 'EQUAL', oldLine: 1, newLine: 1, text: 'ELEMENT("BASE_SALARY") * 0.01' }, { op: 'ADDED', oldLine: null, newLine: 2, text: '+ 100000' }],
    };
    server.use(
      http.get(`${API}/payroll/formulas/${F1}`, () => HttpResponse.json({ formula, versions: [v1, v2] })),
      http.get(`${API}/payroll/formulas/${F1}/compare`, ({ request }) => {
        asked = new URL(request.url);
        return HttpResponse.json(diff);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<FormulaDetailPage formulaId={F1} />);
    await user.click(await screen.findByRole('button', { name: 'Compare versions' }));
    const modal = await screen.findByRole('dialog');
    await user.click(within(modal).getByRole('button', { name: 'Compare' }));
    expect(await within(modal).findByText('+1 lines, −0 lines')).toBeInTheDocument();
    expect(within(modal).getByTestId('formula-diff').querySelector('.diff-added')).toHaveTextContent('+ 100000');
    await waitFor(() => expect(asked?.searchParams.get('from')).toBe(V1));
    expect(asked?.searchParams.get('to')).toBe(V2);
    expect(screen.getByRole('button', { name: 'Try' })).toBeEnabled();
  });
});
