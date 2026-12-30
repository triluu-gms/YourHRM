import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PAYSLIPS_NS } from './i18n';

const COLOURS: Record<string, string> = { PENDING: 'gold', PUBLISHED: 'green', SUPERSEDED: 'default', WITHDRAWN: 'red' };

/** PAY-P2-12 (Dev2 pay-p2): the payslip's run was reversed. */
export function ReversedTag({ reversed }: { reversed?: boolean }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  return reversed ? <Tag color="volcano">{t('reversed')}</Tag> : null;
}

export function PayslipStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}
