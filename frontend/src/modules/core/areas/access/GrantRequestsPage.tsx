import { Select, Space, Tooltip, Typography } from 'antd';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { usePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import {
  GRANT_REQUEST_STATUSES,
  useGrantRequests,
  useWithdrawGrantRequest,
  type GrantRequestStatus,
  type GrantRequestView,
} from './p2Api';
import { ACCESS_P2_NS } from './p2i18n';

/** "valid from – to" with an open end; `validTo` is exclusive on the server, shown as is. */
export function grantPeriod(r: Pick<GrantRequestView, 'validFrom' | 'validTo'>, openEnded: string): string {
  return `${formatDate(r.validFrom)} – ${r.validTo ? formatDate(r.validTo) : openEnded}`;
}

/** Privileged role grant requests (BR-CORE-036): status of each approval, withdraw while pending. */
export function GrantRequestsPage() {
  const { t } = useTranslation(ACCESS_P2_NS);
  const fb = useFeedback();
  const [status, setStatus] = useState<GrantRequestStatus | undefined>('PENDING');
  const query = useGrantRequests(status);
  const withdraw = useWithdrawGrantRequest();
  const canWithdraw = usePermission(P.ROLE_ASSIGNMENT_CREATE);
  const statusLabels = Object.fromEntries(GRANT_REQUEST_STATUSES.map((s) => [s, t(`grantRequests.status.${s}`)]));

  const doWithdraw = async (r: GrantRequestView) => {
    try {
      await withdraw.mutateAsync(r.id);
      fb.done(t('grantRequests.withdrawn'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('grantRequests.title')} subTitle={t('grantRequests.subtitle')} />
      <Space style={{ marginBottom: 12 }}>
        <Select<GrantRequestStatus>
          allowClear
          aria-label={t('grantRequests.field.status')}
          placeholder={t('grantRequests.allStatuses')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={GRANT_REQUEST_STATUSES.map((s) => ({ value: s, label: statusLabels[s] }))}
        />
      </Space>
      <DataTable<GrantRequestView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('grantRequests.field.createdAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          { title: t('grantRequests.field.user'), dataIndex: 'userLogin' },
          {
            title: t('grantRequests.field.role'),
            key: 'role',
            render: (_, r) => `${r.roleCode} – ${r.roleName}`,
          },
          {
            title: t('grantRequests.field.period'),
            key: 'period',
            render: (_, r) => grantPeriod(r, t('grantRequests.openEnded')),
          },
          {
            title: t('grantRequests.field.reason'),
            dataIndex: 'reason',
            render: (v: string) => (
              <Typography.Text ellipsis={{ tooltip: v }} style={{ maxWidth: 240 }}>
                {v}
              </Typography.Text>
            ),
          },
          {
            title: t('grantRequests.field.status'),
            key: 'status',
            render: (_, r) => {
              const tag = <StatusTag status={r.status} labels={statusLabels} />;
              const warnings = r.sodWarnings?.map((w) => w.ruleCode).join(', ');
              const note = r.decisionNote ?? (warnings ? t('grantRequests.sodWarnings', { rules: warnings }) : null);
              return note ? <Tooltip title={note}>{tag}</Tooltip> : tag;
            },
          },
          {
            key: 'actions',
            render: (_, r) =>
              canWithdraw && r.status === 'PENDING' ? (
                <ConfirmButton
                  size="small"
                  title={t('grantRequests.withdrawConfirm')}
                  loading={withdraw.isPending && withdraw.variables === r.id}
                  onConfirm={() => doWithdraw(r)}
                >
                  {t('grantRequests.withdraw')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
