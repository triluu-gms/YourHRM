import { useState } from 'react';
import { Button, Card, Select, Space, Table, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { PEOPLE_STATUSES, type Handoff, type PeopleStatus } from './api';
import { useHandoffActions, useHandoffs } from './queries';
import { CodeTag, NS } from './components';

/** `/recruitment/hire-handoffs`: the retry dashboard of hand-offs to People (NFR-REC-005, BR-REC-052). */
export function HandoffsPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const [status, setStatus] = useState<PeopleStatus[]>(['PENDING', 'FAILED']);
  const handoffs = useHandoffs(status);
  const actions = useHandoffActions();

  return (
    <div>
      <PageHeader title={t('handoffs.title')} subTitle={t('handoffs.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space>
          <Typography.Text>{t('handoffs.filter')}</Typography.Text>
          <Select<PeopleStatus[]>
            mode="multiple"
            aria-label={t('handoffs.filter')}
            style={{ minWidth: 360 }}
            value={status}
            onChange={setStatus}
            options={PEOPLE_STATUSES.map((s) => ({ value: s, label: t(`peopleStatus.${s}`) }))}
          />
        </Space>
      </Card>
      {handoffs.error ? <ProblemAlert error={handoffs.error} style={{ marginBottom: 12 }} /> : null}
      <Table<Handoff>
        rowKey="id"
        size="middle"
        loading={handoffs.isLoading}
        dataSource={handoffs.data ?? []}
        scroll={{ x: 'max-content' }}
        columns={[
          { title: t('common.candidate'), dataIndex: 'candidateName' },
          { title: t('handoffs.type'), render: (_, h) => t(`handoffType.${h.handoffType}`, { defaultValue: h.handoffType }) },
          { title: t('handoffs.startDate'), render: (_, h) => formatDate(h.startDate) },
          { title: t('common.status'), render: (_, h) => <CodeTag group="peopleStatus" code={h.peopleStatus} /> },
          { title: t('handoffs.error'), render: (_, h) => h.peopleErrorMessage ?? h.peopleErrorCode ?? '' },
          { title: t('handoffs.resendCount'), dataIndex: 'resendCount' },
          { title: t('common.date'), render: (_, h) => formatDateTime(h.sentAt ?? h.createdAt) },
          {
            title: t('common.actions'),
            render: (_, h) => (
              <PermissionGate anyOf={P.HIRE_EXECUTE}>
                <Space>
                  {h.peopleStatus === 'FAILED' || h.peopleStatus === 'PENDING' ? (
                    <Button
                      size="small"
                      onClick={() =>
                        actions.resend.mutateAsync(h.id).then(() => feedback.done(t('handoffs.resent'))).catch(feedback.failed)
                      }
                    >
                      {t('handoffs.resend')}
                    </Button>
                  ) : null}
                  {(h.peopleStatus === 'PENDING' || h.peopleStatus === 'ACCEPTED') && !h.startedOn ? (
                    <ConfirmButton
                      size="small"
                      danger
                      title={t('handoffs.withdrawConfirm')}
                      onConfirm={() =>
                        actions.withdraw
                          .mutateAsync({ hireId: h.id, reasonCode: 'CANDIDATE_RENEGED' })
                          .then(() => feedback.done(t('handoffs.withdrawn')))
                          .catch(feedback.failed)
                      }
                    >
                      {t('handoffs.withdraw')}
                    </ConfirmButton>
                  ) : null}
                </Space>
              </PermissionGate>
            ),
          },
        ]}
      />
    </div>
  );
}
