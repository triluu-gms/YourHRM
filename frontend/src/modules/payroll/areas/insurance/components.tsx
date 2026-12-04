import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { INSURANCE_NS } from './i18n';

export const money = (v?: number | null) => (v == null ? null : formatMoney(v));
export const pct = (v?: number | null) => (v == null ? null : `${(v * 100).toLocaleString('vi-VN', { maximumFractionDigits: 3 })}%`);
export const monthLabel = (iso?: string | null) => (iso ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : null);

const STATUS_COLOURS: Record<string, string> = { CONTRIBUTE: 'green', EXEMPT: 'blue', NO_CONTRIBUTION: 'orange', NOT_PARTICIPATING: 'default' };

export function SiStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(INSURANCE_NS);
  return <Tag color={STATUS_COLOURS[status] ?? 'default'}>{t(`siStatus.${status}`, { defaultValue: status })}</Tag>;
}

const RESULT_COLOURS: Record<string, string> = { MATCH: 'green', AMOUNT_DIFFERS: 'red', MISSING_IN_NOTICE: 'orange', MISSING_IN_PAYROLL: 'orange' };

export function C12ResultTag({ result }: { result: string }) {
  const { t } = useTranslation(INSURANCE_NS);
  return <Tag color={RESULT_COLOURS[result] ?? 'default'}>{t(`c12.result.${result}`, { defaultValue: result })}</Tag>;
}

const DECL_COLOURS: Record<string, string> = { DRAFT: 'default', GENERATED: 'blue', EXPORTED: 'green', CANCELLED: 'default' };

export function DeclarationStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(INSURANCE_NS);
  return <Tag color={DECL_COLOURS[status] ?? 'default'}>{t(`declStatus.${status}`, { defaultValue: status })}</Tag>;
}
