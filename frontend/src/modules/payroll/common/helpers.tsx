import { Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { formatDate, ISO_DATE, localizedName } from '@/shared/format';
import { PAY_NS } from './i18n';

/** The UI asks for the last day (inclusive); payroll APIs take the exclusive end (`validTo`). */
export function toExclusiveEnd(lastDay: Dayjs | null | undefined): ISODate | null {
  return lastDay ? lastDay.add(1, 'day').format(ISO_DATE) : null;
}

export function fromExclusiveEnd(validTo: ISODate | null | undefined): Dayjs | null {
  return validTo ? dayjs(validTo).subtract(1, 'day') : null;
}

export function iso(d: Dayjs | null | undefined): ISODate | null {
  return d ? d.format(ISO_DATE) : null;
}

/** Empty strings from Ant inputs become null; strings are trimmed. */
export function clean(v: string | null | undefined): string | null {
  if (v === undefined || v === null) return null;
  const s = v.trim();
  return s === '' ? null : s;
}

export function useName() {
  const { i18n } = useTranslation();
  return (item: { nameVi?: string | null; nameEn?: string | null } | null | undefined) => localizedName(item, i18n.language);
}

/** `[validFrom, validTo)` shown as "from – last day" (or "from – open-ended"). */
export function Validity({ from, to }: { from: ISODate; to?: ISODate | null }) {
  const { t } = useTranslation();
  const last = fromExclusiveEnd(to);
  return (
    <>
      {formatDate(from)} – {last ? formatDate(last.format(ISO_DATE)) : t('common.openEnded')}
    </>
  );
}

const VERSION_COLOURS: Record<string, string> = {
  DRAFT: 'default',
  ACTIVE: 'green',
  PUBLISHED: 'green',
  RETIRED: 'orange',
  SUPERSEDED: 'default',
  INACTIVE: 'default',
  OPEN: 'blue',
  INPUT_CUTOFF: 'gold',
  CLOSED: 'default',
};

/** Status of a configuration version, a calendar or a pay period. */
export function PayStatusTag({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(PAY_NS);
  if (!status) return null;
  return <Tag color={VERSION_COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

/** A submitted / approved run that used a configuration version (its content is frozen for that run). */
export interface RunUsage {
  runId: UUID;
  runNo: string;
  status: string;
  periodFrom: ISODate;
  periodTo: ISODate;
}

export function UsedByRuns({ runs }: { runs: RunUsage[] | null | undefined }) {
  const { t } = useTranslation(PAY_NS);
  if (!runs || runs.length === 0) return <Typography.Text type="secondary">{t('usedBy.none')}</Typography.Text>;
  return (
    <span>
      {runs.map((r) => (
        <Tag key={r.runId} title={`${formatDate(r.periodFrom)} – ${formatDate(r.periodTo)}`}>
          {r.runNo} · {t(`runStatus.${r.status}`, { defaultValue: r.status })}
        </Tag>
      ))}
    </span>
  );
}

/** Compact "yes" tick for boolean flags in tables. */
export function Flag({ on }: { on: boolean | null | undefined }) {
  const { t } = useTranslation();
  return on ? <Tag color="blue">{t('common.yes')}</Tag> : <Typography.Text type="secondary">—</Typography.Text>;
}
