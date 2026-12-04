import { useState } from 'react';
import { Button, DatePicker, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { EmployeeSelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { pitApi, type Commitment } from './api';
import { useCasualPayees, useCommitments, usePitMutation } from './queries';
import { money, PitStatusTag } from './components';
import { CommitmentDrawer } from './forms';
import { PIT_NS } from './i18n';

/** 08/CK-TNCN commitments (income under the threshold, no withholding) of employees and casual payees. */
export function PitCommitmentsPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [year, setYear] = useState(dayjs().year());
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const list = useCommitments({ taxYear: year, employmentId });
  const payees = useCasualPayees({});
  const revoke = usePitMutation(pitApi.revokeCommitment);
  const [creating, setCreating] = useState(false);
  const payeeName = (id?: UUID | null) => payees.data?.find((p) => p.id === id)?.fullName ?? id;

  return (
    <div>
      <PageHeader
        title={tt('commitments.title')}
        subTitle={tt('commitments.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIT_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {tt('commitments.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <DatePicker picker="year" aria-label={tt('field.taxYear')} allowClear={false} value={dayjs().year(year)} onChange={(d) => d && setYear(d.year())} />
          <EmployeeSelect aria-label={tt('field.employee')} style={{ width: 320 }} value={employmentId} onChange={setEmploymentId} />
        </Space>
      </PageHeader>
      {revoke.error ? <ProblemAlert error={revoke.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<Commitment>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('commitments.empty') }}
        columns={[
          { title: tt('field.payeeKind'), dataIndex: 'payeeKind', render: (k: string) => tt(`payeeKind.${k}`, { defaultValue: k }) },
          {
            title: tt('field.payee'),
            key: 'payee',
            render: (_, c) => (c.payeeKind === 'CASUAL' ? payeeName(c.casualPayeeId) : <code title={c.employmentId ?? ''}>{c.employmentId?.slice(-8)}</code>),
          },
          { title: tt('field.taxYear'), dataIndex: 'taxYear' },
          { title: tt('field.estimatedIncome'), dataIndex: 'estimatedIncome', align: 'right', render: money },
          { title: tt('field.taxCode'), dataIndex: 'hasTaxCode', render: (h: boolean) => (h ? <Tag color="green">{tt('auth.yes')}</Tag> : <Tag color="red">{tt('auth.no')}</Tag>) },
          { title: tt('commitments.via'), dataIndex: 'submittedVia', render: (v?: string | null) => (v ? tt(`via.${v}`, { defaultValue: v }) : null) },
          { title: tt('commitments.submittedAt'), dataIndex: 'submittedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, c) =>
              c.status === 'VALID' ? (
                <PermissionGate anyOf={P.PIT_UPDATE}>
                  <ConfirmButton size="small" danger title={tt('commitments.revokeConfirm')} onConfirm={() => revoke.mutateAsync(c.id).then(() => fb.done(tt('commitments.revoked')))}>
                    {tt('commitments.revoke')}
                  </ConfirmButton>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {creating ? <CommitmentDrawer taxYear={year} onClose={() => setCreating(false)} /> : null}
    </div>
  );
}
