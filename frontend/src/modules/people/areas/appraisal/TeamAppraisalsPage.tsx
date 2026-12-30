import { useState } from 'react';
import { Switch, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { AppraisalView } from './api';
import { useTeamAppraisals } from './queries';
import { APPRAISAL_NS } from './i18n';
import { AppraisalStatusTag } from './AppraisalStatusTag';

/** My team's appraisals (MSS, BR-PPL-092): the appraisals I review as line manager; open ones by default. */
export function TeamAppraisalsPage() {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const [includeClosed, setIncludeClosed] = useState(false);
  const query = useTeamAppraisals(includeClosed);

  return (
    <div>
      <PageHeader
        title={ta('team.title')}
        subTitle={ta('team.intro')}
        extra={
          <span>
            <Switch checked={includeClosed} onChange={setIncludeClosed} aria-label={ta('team.includeClosed')} /> {ta('team.includeClosed')}
          </span>
        }
      />
      <DataTable<AppraisalView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta('team.empty') }}
        columns={[
          { title: ta('team.employeeNo'), dataIndex: 'employeeNo' },
          {
            title: ta('team.employee'),
            dataIndex: 'employeeName',
            render: (v: string, a) => (
              <Link to="/people/appraisals/$appraisalId" params={{ appraisalId: a.id }}>
                {v}
              </Link>
            ),
          },
          {
            title: ta('mine.cycle'),
            key: 'cycle',
            render: (_, a) => a.cycleCode ?? ta(`types.${a.appraisalType}`, { defaultValue: a.appraisalType }),
          },
          { title: ta('cycles.period'), key: 'period', render: (_, a) => `${formatDate(a.periodStart)} – ${formatDate(a.periodEnd)}` },
          { title: ta('cycles.phase'), dataIndex: 'status', render: (v: string) => <AppraisalStatusTag status={v} /> },
          {
            title: ta('mine.goals'),
            dataIndex: 'goalsStatus',
            render: (v: string | null) => (v ? <Tag color={v === 'SUBMITTED' ? 'gold' : undefined}>{ta(`goalsStatuses.${v}`, { defaultValue: v })}</Tag> : '—'),
          },
          { title: ta('mine.selfScore'), dataIndex: 'selfScore', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: ta('team.managerScore'), dataIndex: 'managerScore', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: ta('mine.rating'), key: 'rating', render: (_, a) => a.ratingCode ?? a.proposedRatingCode ?? '—' },
        ]}
      />
    </div>
  );
}
