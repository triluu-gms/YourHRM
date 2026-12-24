import { useState } from 'react';
import { Alert, Button, Card, Empty, Skeleton, Space, Table, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { MyPeriod } from './api';
import { useAnswer, useMyConfirmations } from './queries';
import { NS, ReasonModal } from './components';

/** `/attendance/me/timesheet-confirmation`: confirm or dispute my monthly timesheet (BR-ATT-077). */
export function MyTimesheetConfirmationPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const q = useMyConfirmations();
  const answer = useAnswer();
  const [disputing, setDisputing] = useState<MyPeriod | null>(null);
  const enabled = (q.data ?? []).some((p) => p.enabled);

  return (
    <div>
      <PageHeader title={t('confirm.title')} subTitle={t('confirm.subTitle')} />
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && !enabled && q.data.length > 0 && <Alert type="info" showIcon message={t('confirm.disabled')} />}
      {q.data && q.data.length === 0 && <Empty />}
      {/* Dev4 ta-p2-r2 (D-ta-dev4-08): a confirmed timesheet changed by a recalculation */}
      {q.data?.some((p) => p.answer === 'RECONFIRM_REQUIRED') && (
        <Alert style={{ marginBottom: 12 }} type="warning" showIcon message={t('confirm.reconfirmAlert')} />
      )}
      {q.data && enabled && (
        <Card size="small">
          <Table<MyPeriod>
            size="small"
            rowKey="periodId"
            pagination={false}
            dataSource={q.data}
            columns={[
              { title: t('field.period'), render: (_, r) => `${formatDate(r.periodStart)} – ${formatDate(r.periodEnd)}` },
              {
                title: t('field.window'),
                render: (_, r) =>
                  r.open ? `${formatDate(r.windowFrom)} – ${r.windowTo ? formatDate(r.windowTo) : t('confirm.untilClose')}` : <Tag>{t('confirm.closed')}</Tag>,
              },
              {
                title: t('field.answer'),
                render: (_, r) => (
                  <Tag
                    color={
                      r.answer === 'CONFIRMED' ? 'green' : r.answer === 'DISPUTED' ? 'orange' : r.answer === 'RECONFIRM_REQUIRED' ? 'red' : 'default'
                    }
                  >
                    {t(`confirm.answer.${r.answer ?? 'NONE'}`)}
                  </Tag>
                ),
              },
              {
                title: t('field.comment'),
                render: (_, r) => (
                  <>
                    {r.comment ?? ''}
                    {/* Dev4 ta-p2-r3 (D-ta-r2-dev4-02): HR closed the comment-only dispute */}
                    {r.disputeCloseReason && (
                      <div>
                        <Tag color="blue">{t('confirm.disputeClosed', { reason: r.disputeCloseReason })}</Tag>
                      </div>
                    )}
                  </>
                ),
              },
              {
                title: '',
                render: (_, r) =>
                  r.open && (
                    <Space>
                      <Button
                        size="small"
                        type="primary"
                        loading={answer.isPending}
                        onClick={() =>
                          answer.mutate(
                            { periodId: r.periodId, action: 'CONFIRM' },
                            { onSuccess: () => feedback.done(t('confirm.confirmed')), onError: feedback.failed },
                          )
                        }
                      >
                        {t('confirm.confirm')}
                      </Button>
                      <Button size="small" onClick={() => setDisputing(r)}>
                        {t('confirm.dispute')}
                      </Button>
                    </Space>
                  ),
              },
            ]}
          />
        </Card>
      )}
      <ReasonModal
        open={!!disputing}
        title={t('confirm.disputeTitle')}
        label={t('field.comment')}
        loading={answer.isPending}
        onCancel={() => setDisputing(null)}
        onOk={(comment) =>
          disputing &&
          answer.mutate(
            { periodId: disputing.periodId, action: 'DISPUTE', comment },
            {
              onSuccess: () => {
                setDisputing(null);
                feedback.done(t('confirm.disputed'));
              },
              onError: feedback.failed,
            },
          )
        }
      />
    </div>
  );
}
