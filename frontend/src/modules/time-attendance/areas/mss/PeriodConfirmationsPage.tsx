// Dev4 ta-p2-r4 (D-ta-r3-dev4-02)
import { useState } from 'react';
import { Button, Card, Empty, Skeleton, Space, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { EmployeeName, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { isClosableDispute, type Confirmation } from './api';
import { useCloseDispute, usePeriodConfirmations } from './queries';
import { NS, OrgUnitName, ReasonModal } from './components';

const ANSWER_COLOUR: Record<Confirmation['status'], string> = {
  CONFIRMED: 'green',
  DISPUTED: 'red',
  RECONFIRM_REQUIRED: 'orange',
};

/** How a dispute was handled: closed by HR (who, when, why) or through its correction requests. */
export function DisputeClosure({ c }: { c: Confirmation }) {
  const { t } = useTranslation(NS);
  if (c.disputeClosedAt) {
    const at = formatDateTime(c.disputeClosedAt);
    return (
      <Space direction="vertical" size={0}>
        <Tag color="default">
          {c.disputeClosedByName ? t('hrConfirm.closedBy', { name: c.disputeClosedByName, at }) : t('hrConfirm.closedByUnknown', { at })}
        </Tag>
        <Typography.Text type="secondary">{`${t('field.reason')}: ${c.disputeCloseReason ?? ''}`}</Typography.Text>
      </Space>
    );
  }
  if (c.status === 'DISPUTED' && c.correctionIds.length > 0) {
    return <Typography.Text type="secondary">{t('hrConfirm.viaCorrections', { count: c.correctionIds.length })}</Typography.Text>;
  }
  return null;
}

/**
 * `/attendance/periods/$periodId/confirmations`: HR sees the employees' answers of the period (BR-ATT-077) and closes a
 * comment-only dispute with a required reason (`att.timesheet_dispute.close`; the button is hidden without it, the
 * backend re-checks the employee's scope).
 */
export function PeriodConfirmationsPage({ periodId }: { periodId: UUID }) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const q = usePeriodConfirmations(periodId);
  const close = useCloseDispute();
  const canClose = usePermission(P.TIMESHEET_DISPUTE_CLOSE);
  const [closing, setClosing] = useState<Confirmation | null>(null);

  return (
    <div>
      <PageHeader
        title={t('hrConfirm.title')}
        subTitle={t('hrConfirm.subTitle')}
        breadcrumb={[{ label: t('field.period'), to: `/attendance/periods/${periodId}` }, { label: t('hrConfirm.list') }]}
      />
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && q.data.length === 0 && <Empty description={t('hrConfirm.empty')} />}
      {q.data && q.data.length > 0 && (
        <Card size="small">
          <Table<Confirmation>
            size="small"
            rowKey="id"
            pagination={false}
            dataSource={q.data}
            columns={[
              { title: t('field.employee'), render: (_, r) => <EmployeeName id={r.employmentId} /> },
              { title: t('field.unit'), render: (_, r) => <OrgUnitName id={r.orgUnitId} /> },
              {
                title: t('field.status'),
                render: (_, r) => <Tag color={ANSWER_COLOUR[r.status]}>{t(`confirm.answer.${r.status}`)}</Tag>,
              },
              { title: t('field.comment'), render: (_, r) => r.comment ?? '—' },
              { title: t('hrConfirm.answeredAt'), render: (_, r) => formatDateTime(r.answeredAt) },
              { title: t('hrConfirm.closure'), render: (_, r) => <DisputeClosure c={r} /> },
              {
                title: '',
                render: (_, r) =>
                  canClose && isClosableDispute(r) ? (
                    <Button size="small" danger onClick={() => setClosing(r)}>
                      {t('hrConfirm.close')}
                    </Button>
                  ) : null,
              },
            ]}
          />
        </Card>
      )}
      <ReasonModal
        open={!!closing}
        title={t('hrConfirm.closeTitle')}
        label={t('hrConfirm.closeReason')}
        hint={t('hrConfirm.closeHint')}
        loading={close.isPending}
        onCancel={() => setClosing(null)}
        onOk={(reason) =>
          closing &&
          close.mutate(
            { id: closing.id, reason },
            {
              onSuccess: () => {
                setClosing(null);
                feedback.done(t('hrConfirm.closedDone'));
              },
              onError: feedback.failed,
            },
          )
        }
      />
    </div>
  );
}
// end Dev4 ta-p2-r4
