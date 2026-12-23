import { Button, Card, Table, Tag } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http, type ISOInstant, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { mssApi } from './api';
import { NS } from './components';

/** `EscalationStore.Logged` (BR-ATT-084). */
export interface EscalationLogged {
  id: UUID;
  periodId: UUID;
  subjectKind: 'LEAVE' | 'OVERTIME' | 'CORRECTION' | 'TRIP' | 'WFH';
  subjectId: UUID;
  employmentId: UUID;
  workflowInstanceId: UUID;
  tasksMoved: number;
  pendingSince: ISOInstant;
  triggeredBy: string;
  createdAt: ISOInstant;
}

const key = (periodId: UUID) => ['att', 'mss', 'escalations', periodId] as const;

export const usePeriodEscalations = (periodId: UUID) =>
  useQuery({
    queryKey: key(periodId),
    queryFn: () => http.get<EscalationLogged[]>(`/attendance/attendance-periods/${periodId}/escalations`),
  });

/**
 * Requests escalated before the close of a period (BR-ATT-084) and, for holders of `att.escalation.run`, a button that
 * runs the escalation now for the legal entity of the period (the nightly job does it otherwise).
 */
export function EscalationCard({ periodId, legalEntityId }: { periodId: UUID; legalEntityId: UUID }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const qc = useQueryClient();
  const q = usePeriodEscalations(periodId);
  const run = useMutation({
    mutationFn: () => mssApi.runEscalation(legalEntityId),
    onSuccess: () => void qc.invalidateQueries({ queryKey: key(periodId) }),
  });
  return (
    <Card
      size="small"
      title={t('escalation.title')}
      style={{ marginBottom: 16 }}
      extra={
        <PermissionGate anyOf={P.ESCALATION_RUN}>
          <Button
            size="small"
            loading={run.isPending}
            onClick={() =>
              run
                .mutateAsync()
                .then((r) => fb.done(t('escalation.done', { count: r.reduce((n, x) => n + x.escalated, 0) })), fb.failed)
            }
          >
            {t('escalation.run')}
          </Button>
        </PermissionGate>
      }
    >
      <ProblemAlert error={q.error ?? run.error} />
      <Table<EscalationLogged>
        size="small"
        rowKey="id"
        pagination={false}
        loading={q.isLoading}
        dataSource={q.data ?? []}
        locale={{ emptyText: t('escalation.none') }}
        columns={[
          { title: t('escalation.kind'), dataIndex: 'subjectKind', render: (v: string) => <Tag>{t(`escalation.kinds.${v}`)}</Tag> },
          { title: t('escalation.pendingSince'), dataIndex: 'pendingSince', render: (v: string) => formatDateTime(v) },
          { title: t('escalation.escalatedAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          { title: t('escalation.tasksMoved'), dataIndex: 'tasksMoved' },
          { title: t('escalation.triggeredBy'), dataIndex: 'triggeredBy' },
        ]}
      />
    </Card>
  );
}
