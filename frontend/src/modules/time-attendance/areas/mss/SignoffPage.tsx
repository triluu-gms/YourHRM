import { useState } from 'react';
import { Alert, Button, Card, Skeleton, Space, Table, Tag, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { Signoff, SignoffView } from './api';
import { useRevoke, useSign, useSignoffs } from './queries';
import { NS, OrgUnitName, ReasonModal } from './components';

type Unit = SignoffView['units'][number];

/** `/attendance/periods/$periodId/signoffs`: the manager signs off the units of the period (BR-ATT-078). */
export function SignoffPage({ periodId }: { periodId: UUID }) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const q = useSignoffs(periodId);
  const sign = useSign(periodId);
  const revoke = useRevoke();
  const [revoking, setRevoking] = useState<Signoff | null>(null);
  const open = q.data && (q.data.periodStatus === 'OPEN' || q.data.periodStatus === 'IN_REVIEW');

  return (
    <div>
      <PageHeader title={t('signoff.title')} subTitle={t('signoff.subTitle')} />
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && (
        <Card size="small">
          <Alert
            style={{ marginBottom: 12 }}
            type={q.data.required ? 'info' : 'success'}
            showIcon
            message={t(q.data.required ? 'signoff.required' : 'signoff.optional')}
          />
          <Table<Unit>
            size="small"
            rowKey="orgUnitId"
            pagination={false}
            dataSource={q.data.units}
            columns={[
              { title: t('field.unit'), render: (_, r) => <OrgUnitName id={r.orgUnitId} /> },
              { title: t('field.employees'), dataIndex: 'employees' },
              { title: t('field.openExceptions'), render: (_, r) => (r.openExceptions > 0 ? <Tag color="orange">{r.openExceptions}</Tag> : 0) },
              { title: t('field.openRequests'), render: (_, r) => (r.openRequests > 0 ? <Tag color="gold">{r.openRequests}</Tag> : 0) },
              { title: t('field.disputed'), render: (_, r) => (r.disputed > 0 ? <Tag color="red">{r.disputed}</Tag> : 0) },
              // Dev4 ta-p2-r2 (D-ta-dev4-09): disputes still being handled block the sign-off
              {
                title: t('field.openDisputes'),
                render: (_, r) => ((r.openDisputes ?? 0) > 0 ? <Tag color="red">{r.openDisputes}</Tag> : 0),
              },
              {
                title: t('field.signoff'),
                render: (_, r) =>
                  r.signoff ? (
                    <Space size={4}>
                      <Tag color={r.signoff.status === 'SIGNED' ? 'green' : 'default'}>{t(`signoff.state.${r.signoff.status}`)}</Tag>
                      {formatDateTime(r.signoff.status === 'SIGNED' ? r.signoff.signedAt : r.signoff.revokedAt)}
                      {r.signoff.status === 'REVOKED' && r.signoff.autoRevoked && (
                        <Tag color="orange">{t('signoff.autoRevoked')}</Tag>
                      )}
                    </Space>
                  ) : (
                    <Tag>{t('signoff.notSigned')}</Tag>
                  ),
              },
              {
                title: '',
                render: (_, r) =>
                  !open ? null : r.signoff?.status === 'SIGNED' ? (
                    <Button size="small" onClick={() => setRevoking(r.signoff ?? null)}>
                      {t('signoff.revoke')}
                    </Button>
                  ) : (r.openDisputes ?? 0) > 0 ? (
                    <Tooltip title={t('signoff.blockedByDisputes')}>
                      <Button size="small" type="primary" disabled>
                        {t('signoff.sign')}
                      </Button>
                    </Tooltip>
                  ) : (
                    <ConfirmButton
                      size="small"
                      type="primary"
                      title={t('signoff.sign')}
                      onConfirm={() =>
                        sign.mutateAsync({ orgUnitId: r.orgUnitId }).then(() => feedback.done(t('signoff.signed')), feedback.failed)
                      }
                    >
                      {t('signoff.sign')}
                    </ConfirmButton>
                  ),
              },
            ]}
          />
        </Card>
      )}
      <ReasonModal
        open={!!revoking}
        title={t('signoff.revokeTitle')}
        label={t('field.reason')}
        loading={revoke.isPending}
        onCancel={() => setRevoking(null)}
        onOk={(reason) =>
          revoking &&
          revoke.mutate(
            { id: revoking.id, reason },
            {
              onSuccess: () => {
                setRevoking(null);
                feedback.done(t('signoff.revoked'));
              },
              onError: feedback.failed,
            },
          )
        }
      />
    </div>
  );
}
