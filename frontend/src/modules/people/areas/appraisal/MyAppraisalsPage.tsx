import { Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { AppraisalView } from './api';
import { useAcknowledge, useMyAppraisals } from './queries';
import { APPRAISAL_NS } from './i18n';

/** My appraisals (ESS, BR-PPL-092): goals status, self score, final score and rating once finalised; acknowledge. */
export function MyAppraisalsPage() {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const query = useMyAppraisals();
  const acknowledge = useAcknowledge();
  const canOpen = usePermission(P.ESS_REQUEST);

  const ack = async (a: AppraisalView) => {
    try {
      await acknowledge.mutateAsync({ id: a.id });
      fb.done(ta('mine.acknowledged'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={ta('mine.title')} subTitle={ta('mine.intro')} />
      <DataTable<AppraisalView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta('mine.empty') }}
        columns={[
          {
            title: ta('mine.cycle'),
            key: 'cycle',
            render: (_, a) => {
              const label = a.cycleCode ?? ta(`types.${a.appraisalType}`, { defaultValue: a.appraisalType });
              return canOpen ? (
                <Link to="/people/me/appraisals/$appraisalId" params={{ appraisalId: a.id }}>
                  {label}
                </Link>
              ) : (
                label
              );
            },
          },
          { title: ta('cycles.period'), key: 'period', render: (_, a) => `${formatDate(a.periodStart)} – ${formatDate(a.periodEnd)}` },
          {
            title: ta('mine.goals'),
            dataIndex: 'goalsStatus',
            render: (v: string | null) => (v ? <Tag>{ta(`goalsStatuses.${v}`, { defaultValue: v })}</Tag> : '—'),
          },
          { title: ta('mine.selfScore'), dataIndex: 'selfScore', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: ta('mine.score'),
            key: 'score',
            align: 'right',
            render: (_, a) => (a.finalisedAt ? (a.score ?? '—') : <Tag>{ta('mine.pending')}</Tag>),
          },
          { title: ta('mine.rating'), dataIndex: 'ratingCode', render: (v: string | null) => (v ? <Tag color="green">{v}</Tag> : '—') },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, a) =>
              a.acknowledgedAt ? (
                formatDateTime(a.acknowledgedAt)
              ) : a.finalisedAt ? (
                <ConfirmButton type="link" size="small" title={ta('mine.acknowledge')} onConfirm={() => ack(a)}>
                  {ta('mine.acknowledge')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
