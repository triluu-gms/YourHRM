import { useState } from 'react';
import { Select, Space } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { OPENING_STATUSES, type Opening } from './api';
import { RecStatus, useOrgUnitName } from './components';
import { useOpenings } from './queries';
import { PLANNING_NS } from './i18n';

/** Job openings (BR-REC-013) with their live channels. */
export function OpeningsPage() {
  const { t } = useTranslation(PLANNING_NS);
  const navigate = useNavigate();
  const unitName = useOrgUnitName();
  const [status, setStatus] = useState<string | undefined>();
  const query = useOpenings({ status });
  return (
    <div>
      <PageHeader title={t('opening.title')} subTitle={t('opening.subtitle')} />
      <Space style={{ marginBottom: 12 }}>
        <Select<string>
          allowClear
          aria-label={t('common.status')}
          placeholder={t('common.status')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={OPENING_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </Space>
      <DataTable<Opening>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('opening.empty') }}
        onRow={(row) => ({ style: { cursor: 'pointer' }, onClick: () => void navigate({ to: '/recruitment/openings/$openingId', params: { openingId: row.id } }) })}
        columns={[
          {
            title: t('common.code'),
            dataIndex: 'code',
            render: (code: string, row) => (
              <Link to="/recruitment/openings/$openingId" params={{ openingId: row.id }} onClick={(e) => e.stopPropagation()}>
                {code}
              </Link>
            ),
          },
          { title: t('opening.titleVi'), dataIndex: 'titleVi' },
          { title: t('opening.requisition'), dataIndex: 'requisitionCode' },
          { title: t('common.orgUnit'), key: 'unit', render: (_, r) => unitName(r.orgUnitId) },
          { title: t('common.vacancies'), dataIndex: 'vacancies', align: 'right' },
          { title: t('opening.visibility'), dataIndex: 'visibility', render: (v: string) => t(`visibility.${v}`) },
          { title: t('common.createdAt'), dataIndex: 'openedAt', render: (d?: string | null) => formatDate(d) },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <RecStatus status={s} /> },
        ]}
      />
    </div>
  );
}
