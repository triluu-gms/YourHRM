import { Select, Tag, Typography, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { formatMoney } from '@/shared/format';
import { legalEntityLabel } from './api';
import { useLegalEntities } from './queries';
import { GOLIVE_NS } from './i18n';

/** Legal entity picker over Core's lookup (the saas module may not import Core's own picker). */
export function LegalEntitySelect(props: Omit<SelectProps<UUID>, 'options' | 'loading'>) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  const options = (q.data ?? []).map((le) => ({ value: le.id, label: legalEntityLabel(le, i18n.language) }));
  return <Select<UUID> showSearch optionFilterProp="label" allowClear loading={q.isLoading} options={options} {...props} />;
}

export function LegalEntityName({ id, fallback }: { id: UUID | null | undefined; fallback?: string }) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  if (!id) return null;
  const le = q.data?.find((x) => x.id === id);
  return <>{le ? legalEntityLabel(le, i18n.language) : (fallback ?? id.slice(0, 8))}</>;
}

const toNumber = (v: number | string | null | undefined) => (v === null || v === undefined || v === '' ? null : Number(v));

/** An amount right-aligned in VND; a null value renders as an em dash. */
export function Amount({ value }: { value: number | string | null | undefined }) {
  const n = toNumber(value);
  if (n === null || Number.isNaN(n)) return <Typography.Text type="secondary">—</Typography.Text>;
  return <>{formatMoney(n)}</>;
}

/** A difference: green when zero, red otherwise, with its sign. */
export function Difference({ value }: { value: number | string | null | undefined }) {
  const n = toNumber(value);
  if (n === null || Number.isNaN(n)) return <Typography.Text type="secondary">—</Typography.Text>;
  if (n === 0) return <Typography.Text type="success">0</Typography.Text>;
  return <Typography.Text type="danger">{(n > 0 ? '+' : '') + formatMoney(n)}</Typography.Text>;
}

const COLOURS: Record<string, string> = {
  DONE: 'green',
  MATCHED: 'green',
  SIGNED: 'green',
  APPROVED: 'green',
  APPLIED: 'green',
  COMMITTED: 'green',
  EXPLAINED: 'blue',
  SKIPPED: 'default',
  NOT_REQUIRED: 'default',
  SUPERSEDED: 'default',
  DRAFT: 'default',
  IN_PROGRESS: 'processing',
  SUBMITTED: 'gold',
  PENDING: 'gold',
  NOT_STARTED: 'orange',
  OPEN: 'blue',
  LOCKED: 'purple',
  UNEXPLAINED: 'red',
  DIFFERENT: 'red',
  UNMAPPED: 'orange',
  REJECTED: 'red',
  FAILED: 'red',
};

/** A status of this area, translated from `<group>.<CODE>` in the area namespace (falls back to the code). */
export function AreaStatus({ group, status }: { group: string; status: string | null | undefined }) {
  const { t } = useTranslation(GOLIVE_NS);
  if (!status) return null;
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`${group}.${status}`, { defaultValue: status })}</Tag>;
}
