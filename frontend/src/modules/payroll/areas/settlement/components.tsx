import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { SETTLEMENT_NS } from './i18n';

export const money = (v?: number | null) => (v == null ? null : formatMoney(v));

const COLOURS: Record<string, string> = {
  OPEN: 'gold',
  CALCULATED: 'blue',
  SUBMITTED: 'gold',
  APPROVED: 'green',
  PAID: 'cyan',
  CLOSED: 'default',
  CANCELLED: 'default',
};

export function SettlementStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(SETTLEMENT_NS);
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}
