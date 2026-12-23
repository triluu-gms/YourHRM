import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Modal, Radio, Select, Space, Table, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import type { DayPart, LeaveRequestRow } from './api';
import { leaveKeys } from './queries';
import { formatQty, NS, toIso } from './components';

// Dev4 ta-p2: BR-ATT-066 (cancel / shorten an approved leave) and BR-ATT-064 (SI sick days against the entitlement)

const BASE = '/attendance';

/** `LeaveCancellationStore.Cancellation`. */
export interface Cancellation {
  id: UUID;
  leaveRequestId: UUID;
  action: 'CANCEL' | 'SHORTEN';
  actorRole: 'EMPLOYEE' | 'HR';
  reason: string;
  oldEndDate: ISODate;
  oldEndPart: DayPart;
  newEndDate?: ISODate | null;
  newEndPart?: DayPart | null;
  oldDurationDays: number;
  newDurationDays: number;
  refundedDays: number;
  retro: boolean;
  createdAt: ISOInstant;
}

/** `LeaveCancellationService.Outcome`. */
export interface CancelOutcome {
  request: LeaveRequestRow;
  action: 'CANCEL' | 'SHORTEN';
  refundedDays: number;
  retro: boolean;
}

/** `SiSickLeaveTracker.Usage`. */
export interface SiSickUsage {
  employmentId: UUID;
  year: number;
  usedDays: number;
  pendingDays: number;
  entitlementDays?: number | null;
  siYears?: number | null;
  hazardous: boolean;
  remainingDays?: number | null;
  status: 'OK' | 'NEAR' | 'EXCEEDED' | 'UNKNOWN';
  requests: { requestId: UUID; leaveTypeCode: string; startDate: ISODate; endDate: ISODate; status: string; daysInYear: number }[];
}

export const leaveP2Api = {
  cancel: (id: UUID, reason: string) => http.post<CancelOutcome>(`${BASE}/leave-requests/${id}/cancel`, { reason }),
  shorten: (id: UUID, body: { newEndDate: ISODate; newEndPart: DayPart; reason: string }) =>
    http.post<CancelOutcome>(`${BASE}/leave-requests/${id}/shorten`, body),
  cancellations: (id: UUID) => http.get<Cancellation[]>(`${BASE}/leave-requests/${id}/cancellations`),
  siSickUsage: (employmentId: UUID, year?: number) =>
    http.get<SiSickUsage>(`${BASE}/employments/${employmentId}/si-sick-usage`, { params: { year } }),
  mySiSickUsage: (year?: number) => http.get<SiSickUsage>(`${BASE}/me/si-sick-usage`, { params: { year } }),
};

export const useCancellations = (id: UUID, enabled = true) =>
  useQuery({ queryKey: [...leaveKeys.request(id), 'cancellations'], queryFn: () => leaveP2Api.cancellations(id), enabled });

export const useSiSickUsage = (employmentId: UUID, year?: number, enabled = true) =>
  useQuery({
    queryKey: [...leaveKeys.all, 'employment', employmentId, 'si-sick', year ?? null],
    queryFn: () => leaveP2Api.siSickUsage(employmentId, year),
    enabled,
  });

function useCancelOrShorten(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { mode: 'CANCEL' | 'SHORTEN'; reason: string; newEndDate?: ISODate; newEndPart?: DayPart }) =>
      v.mode === 'CANCEL'
        ? leaveP2Api.cancel(id, v.reason)
        : leaveP2Api.shorten(id, { newEndDate: v.newEndDate as ISODate, newEndPart: v.newEndPart ?? 'FULL', reason: v.reason }),
    onSuccess: () => void qc.invalidateQueries({ queryKey: leaveKeys.all }),
  });
}

/** Button + modal: cancel or shorten an APPROVED leave with a reason (the server decides employee vs HR). */
export function CancelLeaveButton({ r }: { r: LeaveRequestRow }) {
  const { t } = useTranslation(NS);
  const [open, setOpen] = useState(false);
  if (r.status !== 'APPROVED') return null;
  return (
    <PermissionGate anyOf={P.LEAVE_REQUEST_CREATE}>
      <Button danger onClick={() => setOpen(true)}>
        {t('p2.cancelOrShorten')}
      </Button>
      <CancelLeaveModal r={r} open={open} onClose={() => setOpen(false)} />
    </PermissionGate>
  );
}

function CancelLeaveModal({ r, open, onClose }: { r: LeaveRequestRow; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const run = useCancelOrShorten(r.id);
  const [mode, setMode] = useState<'CANCEL' | 'SHORTEN'>('CANCEL');
  const [reason, setReason] = useState('');
  const [end, setEnd] = useState<Dayjs | null>(null);
  const [part, setPart] = useState<DayPart>('FULL');
  const hourly = r.requestUnit === 'HOUR';
  const ready = reason.trim().length > 0 && (mode === 'CANCEL' || !!end);
  return (
    <Modal
      open={open}
      title={t('p2.cancelTitle')}
      okText={tc('action.confirm')}
      cancelText={tc('action.cancel')}
      okButtonProps={{ danger: true, disabled: !ready, loading: run.isPending }}
      onCancel={onClose}
      destroyOnHidden
      onOk={async () => {
        try {
          const out = await run.mutateAsync({ mode, reason: reason.trim(), newEndDate: toIso(end) ?? undefined, newEndPart: part });
          fb.done(t(out.retro ? 'p2.doneRetro' : 'p2.done', { days: formatQty(out.refundedDays) }));
          onClose();
        } catch {
          /* shown below */
        }
      }}
    >
      <Alert type="info" showIcon message={t('p2.cancelHint')} style={{ marginBottom: 12 }} />
      {run.error ? <ProblemAlert error={run.error} style={{ marginBottom: 12 }} /> : null}
      <Form layout="vertical">
        <Form.Item>
          <Radio.Group value={mode} onChange={(e) => setMode(e.target.value)}>
            <Radio value="CANCEL">{t('p2.modeCancel')}</Radio>
            <Radio value="SHORTEN" disabled={hourly}>
              {t('p2.modeShorten')}
            </Radio>
          </Radio.Group>
        </Form.Item>
        {mode === 'SHORTEN' ? (
          <Space>
            <Form.Item label={t('p2.newEndDate')} required>
              <DatePicker
                aria-label={t('p2.newEndDate')}
                format={DATE_FORMAT}
                value={end}
                onChange={setEnd}
                disabledDate={(d) => d.isBefore(r.startDate, 'day') || d.isAfter(r.endDate, 'day')}
              />
            </Form.Item>
            <Form.Item label={t('p2.newEndPart')}>
              <Select
                aria-label={t('p2.newEndPart')}
                style={{ width: 140 }}
                value={part}
                onChange={setPart}
                options={[
                  { value: 'FULL', label: t('p2.partFull') },
                  { value: 'AM', label: t('p2.partAm') },
                ]}
              />
            </Form.Item>
          </Space>
        ) : null}
        <Form.Item label={tc('field.reason')} required>
          <Input.TextArea aria-label={tc('field.reason')} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** History of cancels / shortenings of a request; hidden when there is none. */
export function CancellationHistoryCard({ requestId }: { requestId: UUID }) {
  const { t } = useTranslation(NS);
  const q = useCancellations(requestId);
  if (!q.data?.length) return null;
  return (
    <Card title={t('p2.historyTitle')} style={{ marginBottom: 16 }}>
      <Table<Cancellation>
        size="small"
        rowKey="id"
        pagination={false}
        dataSource={q.data}
        columns={[
          { title: t('p2.when'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          { title: t('p2.action'), dataIndex: 'action', render: (v: string) => t(v === 'CANCEL' ? 'p2.modeCancel' : 'p2.modeShorten') },
          { title: t('p2.by'), dataIndex: 'actorRole', render: (v: string) => t(v === 'HR' ? 'p2.byHr' : 'p2.byEmployee') },
          {
            title: t('p2.end'),
            render: (_: unknown, c) => (c.newEndDate ? `${formatDate(c.oldEndDate)} → ${formatDate(c.newEndDate)}` : formatDate(c.oldEndDate)),
          },
          { title: t('p2.refunded'), dataIndex: 'refundedDays', render: (v: number) => formatQty(v) },
          { title: t('p2.retro'), dataIndex: 'retro', render: (v: boolean) => (v ? <Tag color="orange">{t('p2.retro')}</Tag> : null) },
          { title: t('p2.reason'), dataIndex: 'reason' },
        ]}
      />
    </Card>
  );
}

const STATUS_COLOR: Record<SiSickUsage['status'], string> = { OK: 'green', NEAR: 'gold', EXCEEDED: 'red', UNKNOWN: 'default' };

/** SI sick days of the year of the request against the SI entitlement (information only, BR-ATT-064). */
export function SiSickUsageCard({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(NS);
  const q = useSiSickUsage(employmentId, year);
  if (q.error) return null; // no balance-view permission on this employee: nothing to show
  const u = q.data;
  if (!u) return null;
  return (
    <Card title={t('p2.siSickTitle', { year: u.year })} style={{ marginBottom: 16 }} extra={<Tag color={STATUS_COLOR[u.status]}>{t(`p2.siStatus.${u.status}`)}</Tag>}>
      <Space size="large" wrap>
        <span>{t('p2.siUsed', { value: formatQty(u.usedDays) })}</span>
        <span>{t('p2.siPending', { value: formatQty(u.pendingDays) })}</span>
        <span>{u.entitlementDays == null ? t('p2.siEntitlementUnknown') : t('p2.siEntitlement', { value: formatQty(u.entitlementDays) })}</span>
        {u.remainingDays == null ? null : <span>{t('p2.siRemaining', { value: formatQty(u.remainingDays) })}</span>}
        {u.siYears == null ? null : <span>{t('p2.siYears', { value: formatQty(u.siYears) })}</span>}
        {u.hazardous ? <Tag>{t('p2.siHazardous')}</Tag> : null}
      </Space>
    </Card>
  );
}
