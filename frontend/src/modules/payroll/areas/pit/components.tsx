import { Alert, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { PIT_NS } from './i18n';

export const money = (v?: number | null) => (v == null ? null : formatMoney(v));
export const monthLabel = (iso?: string | null) => (iso ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : null);

const COLOURS: Record<string, string> = {
  DRAFT: 'default',
  GENERATED: 'blue',
  CALCULATED: 'blue',
  APPROVED: 'green',
  EXPORTED: 'cyan',
  SUBMITTED: 'green',
  PAID: 'green',
  CANCELLED: 'default',
  PENDING: 'gold',
  AUTHORISED: 'green',
  DECLINED: 'default',
  WITHDRAWN: 'orange',
  NOT_ELIGIBLE: 'red',
  VALID: 'green',
  EXCEEDED: 'red',
  REVOKED: 'default',
  OPEN: 'gold',
  SENT: 'blue',
  ACCEPTED: 'green',
  DISMISSED: 'default',
  NO_ACTION: 'default',
  ACTIVE: 'green',
  CLOSED: 'default',
  ISSUED: 'green',
  REPLACED: 'orange',
  INACTIVE: 'default',
  ANONYMISED: 'purple',
  INCLUDED: 'green',
  SETTLED: 'green',
  NONE: 'default',
};

/** Every PIT status code, labelled from `pay-pit:status.*`. */
export function PitStatusTag({ status }: { status?: string | null }) {
  const { t } = useTranslation(PIT_NS);
  if (!status) return null;
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

export function ResidencyTag({ residency }: { residency?: string | null }) {
  const { t } = useTranslation(PIT_NS);
  if (!residency) return null;
  return <Tag color={residency === 'NON_RESIDENT' ? 'orange' : 'default'}>{t(`residency.${residency}`, { defaultValue: residency })}</Tag>;
}

/** Server notes (free text from the backend) as a list in an alert. */
export function NotesAlert({ notes, type = 'info' }: { notes?: string[] | null; type?: 'info' | 'warning' }) {
  if (!notes || notes.length === 0) return null;
  return (
    <Alert
      type={type}
      showIcon
      style={{ marginBottom: 12 }}
      message={
        <ul style={{ margin: 0, paddingLeft: 16 }}>
          {notes.map((n) => (
            <li key={n}>{n}</li>
          ))}
        </ul>
      }
    />
  );
}
