import { Alert, List, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { formatDateTime } from '@/shared/format';
import type { Finding, InterviewView } from './api';
import { NS } from './i18n';

export { NS };

const COLORS: Record<string, string> = {
  SCHEDULED: 'blue',
  COMPLETED: 'green',
  CANCELLED: 'default',
  NO_SHOW: 'red',
  DRAFT: 'default',
  PENDING_APPROVAL: 'gold',
  APPROVED: 'cyan',
  SENT: 'blue',
  ACCEPTED: 'green',
  DECLINED: 'red',
  REJECTED: 'red',
  EXPIRED: 'default',
  RENEGED: 'volcano',
  SUBMITTED: 'green',
};

/** Status of an interview, offer, scorecard or assessment (`rec-selection:status.*`). */
export function StatusTag({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(NS);
  if (!status) return null;
  return <Tag color={COLORS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

export function InterviewWhen({ interview }: { interview: InterviewView }) {
  return <>{interview.scheduledStartAt ? formatDateTime(interview.scheduledStartAt) : '—'}</>;
}

/** The findings carried by a 422 `offer-checks-failed` (its `findings` property), else none. */
export function findingsOf(e: unknown): Finding[] {
  if (e instanceof ApiProblem && Array.isArray((e.problem as Record<string, unknown>).findings)) {
    return (e.problem as Record<string, unknown>).findings as Finding[];
  }
  return [];
}

/** Offer checks: BLOCK in red (stops submit and send), WARN in orange. */
export function FindingsList({ findings }: { findings: Finding[] }) {
  const { t } = useTranslation(NS);
  if (findings.length === 0) return <Alert type="success" showIcon message={t('offer.noFindings')} />;
  return (
    <List
      size="small"
      dataSource={findings}
      renderItem={(f) => (
        <List.Item>
          <Tag color={f.severity === 'BLOCK' ? 'red' : 'orange'}>{f.severity}</Tag>
          <span data-testid={`finding-${f.code}`}>{t(`finding.${f.code}`, { defaultValue: f.message })}</span>
        </List.Item>
      )}
    />
  );
}

/** A ratio (0.3333) as a percentage text. */
export function percent(v: number | null | undefined): string {
  if (v === null || v === undefined) return '—';
  return `${new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 1 }).format(v * 100)} %`;
}
