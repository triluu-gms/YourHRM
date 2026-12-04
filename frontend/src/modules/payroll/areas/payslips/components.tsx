import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PAYSLIPS_NS } from './i18n';

const COLOURS: Record<string, string> = { PENDING: 'gold', PUBLISHED: 'green', SUPERSEDED: 'default', WITHDRAWN: 'red' };

export function PayslipStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}
