import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { REORG_NS } from './i18n';

const COLOURS: Record<string, string> = {
  DRAFT: 'default',
  PENDING_APPROVAL: 'gold',
  SCHEDULED: 'blue',
  ACTIVATING: 'processing',
  ACTIVE: 'green',
  ACTIVATED_WITH_ERRORS: 'volcano',
  REJECTED: 'red',
  CANCELLED: 'default',
};

export function ReorgStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(REORG_NS);
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}
