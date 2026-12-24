import { afterEach, describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { ApiProblem } from '@/shared/api';
import { changeLanguage, registerProblemMessages } from '@/shared/i18n';
import { ProblemAlert } from './ProblemAlert';

registerProblemMessages({
  vi: { 'e2e-known': 'Thông điệp đã dịch.', 'violation-e2e-rule': 'Quy tắc vi phạm đến tháng {month}.' },
  en: { 'e2e-known': 'Translated message.', 'violation-e2e-rule': 'Rule broken until {month}.' },
});

const problem = (extra: Record<string, unknown> = {}) =>
  new ApiProblem({ status: 422, code: 'e2e-known', detail: 'English server detail', ...extra });

describe('ProblemAlert (FE-BUG-010)', () => {
  afterEach(() => changeLanguage('vi'));

  it('hides the English detail under a translated title in Vietnamese', async () => {
    await changeLanguage('vi');
    render(<ProblemAlert error={problem()} />);
    expect(screen.getByText('Thông điệp đã dịch.')).toBeInTheDocument();
    expect(screen.queryByText('English server detail')).not.toBeInTheDocument();
  });

  it('keeps the detail in English and falls back to it without a translation', async () => {
    await changeLanguage('en');
    const { unmount } = render(<ProblemAlert error={problem()} />);
    expect(screen.getByText('English server detail')).toBeInTheDocument();
    unmount();
    render(<ProblemAlert error={new ApiProblem({ status: 422, code: 'e2e-unknown', detail: 'Only detail' })} />);
    expect(screen.getByText('Only detail')).toBeInTheDocument();
  });

  it('translates the violations with their month', async () => {
    await changeLanguage('vi');
    render(<ProblemAlert error={problem({ violations: [{ code: 'e2e-rule', message: 'x', month: '2038-05-01' }] })} />);
    expect(screen.getByText('Quy tắc vi phạm đến tháng 05/2038.')).toBeInTheDocument();
    expect(screen.queryByText('English server detail')).not.toBeInTheDocument();
  });

  it('shows upload-too-large with the limit in MB from maxUploadBytes (D-rec-r3-dev4-03)', async () => {
    await changeLanguage('vi');
    const { unmount } = render(
      <ProblemAlert error={new ApiProblem({ status: 413, code: 'upload-too-large', maxUploadBytes: 40 * 1024 * 1024 })} />,
    );
    expect(screen.getByText('Tệp tải lên quá lớn: vượt giới hạn 40 MB. Hãy chọn tệp nhỏ hơn hoặc tải từng tệp.')).toBeInTheDocument();
    unmount();
    await changeLanguage('en');
    render(<ProblemAlert error={new ApiProblem({ status: 413, code: 'upload-too-large' })} />);
    expect(screen.getByText('The upload is too large: it exceeds the 20 MB limit. Choose a smaller file or upload one file at a time.')).toBeInTheDocument();
  });
});
