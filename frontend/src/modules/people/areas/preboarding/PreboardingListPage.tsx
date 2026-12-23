import { useState } from 'react';
import { Alert, Button, Drawer, Input, Modal, Select, Space, Table, Tag, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PeoplePermissions as P } from '../../permissions';
import {
  INVITATION_STATUSES,
  preboardingApi,
  type InvitationStatus,
  type InvitationView,
  type IssuedLink,
  type ItemView,
} from './api';
import { PREBOARDING_NS } from './i18n';

const keys = { all: ['people', 'preboarding'] as const };

/** Pre-hire documents of direct hires (BR-PPL-061): issue the portal link, review the items. */
export function PreboardingListPage() {
  const { t } = useTranslation(PREBOARDING_NS);
  const qc = useQueryClient();
  const feedback = useFeedback();
  const [status, setStatus] = useState<InvitationStatus | undefined>();
  const [issued, setIssued] = useState<IssuedLink | null>(null);
  const [reviewing, setReviewing] = useState<InvitationView | null>(null);
  const query = useQuery({ queryKey: [...keys.all, 'list', status], queryFn: () => preboardingApi.list(status) });
  const link = useMutation({
    mutationFn: (inv: InvitationView) => preboardingApi.link(inv.employmentId),
    onSuccess: (r) => {
      setIssued(r);
      void qc.invalidateQueries({ queryKey: keys.all });
    },
    onError: feedback.failed,
  });

  return (
    <div>
      <PageHeader title={t('title')}>
        <Select<InvitationStatus>
          allowClear
          aria-label={t('field.status')}
          placeholder={t('allStatuses')}
          style={{ width: 220 }}
          value={status}
          onChange={setStatus}
          options={INVITATION_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </PageHeader>
      <DataTable<InvitationView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, r) => `${r.employeeNo} · ${r.employeeName}` },
          { title: t('field.hireDate'), dataIndex: 'hireDate', render: (v: string) => formatDate(v) },
          { title: t('field.status'), dataIndex: 'status', render: (v: InvitationStatus) => <Tag>{t(`status.${v}`)}</Tag> },
          { title: t('field.progress'), key: 'p', render: (_, r) => `${r.settledMandatoryItems}/${r.mandatoryItems}` },
          { title: t('field.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => formatDateTime(v) },
          {
            key: 'actions',
            render: (_, r) => (
              <Space>
                <PermissionGate anyOf={P.PREBOARDING_MANAGE}>
                  {r.status !== 'COMPLETED' && r.status !== 'CANCELLED' ? (
                    <Button size="small" loading={link.isPending} onClick={() => link.mutate(r)}>
                      {t('action.link')}
                    </Button>
                  ) : null}
                </PermissionGate>
                <Button size="small" onClick={() => setReviewing(r)}>
                  {t('action.review')}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Modal open={issued !== null} title={t('linkTitle')} footer={null} onCancel={() => setIssued(null)}>
        <Alert type="info" showIcon message={t('linkHint')} style={{ marginBottom: 12 }} />
        <Typography.Paragraph copyable code>
          {issued ? `${window.location.origin}${issued.portalPath}` : ''}
        </Typography.Paragraph>
      </Modal>
      {reviewing ? <ReviewDrawer employmentId={reviewing.employmentId} onClose={() => setReviewing(null)} /> : null}
    </div>
  );
}

function ReviewDrawer({ employmentId, onClose }: { employmentId: string; onClose: () => void }) {
  const { t, i18n } = useTranslation(PREBOARDING_NS);
  const qc = useQueryClient();
  const feedback = useFeedback();
  const [rejecting, setRejecting] = useState<{ item: ItemView; action: 'reject' | 'waive' } | null>(null);
  const [reason, setReason] = useState('');
  const query = useQuery({ queryKey: [...keys.all, 'detail', employmentId], queryFn: () => preboardingApi.get(employmentId) });
  const review = useMutation({
    mutationFn: (a: { item: ItemView; action: 'verify' | 'reject' | 'waive'; reason?: string }) =>
      preboardingApi.review(a.item.id, a.action, a.item.version, a.reason),
    onSuccess: () => {
      setRejecting(null);
      setReason('');
      void qc.invalidateQueries({ queryKey: keys.all });
    },
    onError: feedback.failed,
  });
  const inv = query.data;
  const actionable = inv && (inv.status === 'OPEN' || inv.status === 'SUBMITTED' || inv.status === 'PREPARED');
  return (
    <Drawer open width={760} onClose={onClose} title={inv ? `${inv.employeeNo} · ${inv.employeeName}` : ''}>
      <Table<ItemView>
        rowKey="id"
        size="small"
        pagination={false}
        loading={query.isLoading}
        dataSource={inv?.items ?? []}
        columns={[
          {
            title: t('field.item'),
            key: 'name',
            render: (_, i) => (
              <Space direction="vertical" size={0}>
                <span>{i18n.language.startsWith('en') ? i.nameEn : i.nameVi}</span>
                {i.mandatory ? <Typography.Text type="secondary">{t('mandatory')}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: t('field.value'),
            key: 'value',
            render: (_, i) =>
              i.kind === 'DOCUMENT'
                ? i.documentId
                  ? t('document')
                  : ''
                : i.kind === 'CONSENT'
                  ? i.hasValue
                    ? t('consent')
                    : ''
                  : i.kind === 'SENSITIVE'
                    ? i.valueLast4
                      ? `••••${i.valueLast4}`
                      : ''
                    : (i.valueText ?? ''),
          },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => t(`status.${v}`) },
          {
            key: 'actions',
            render: (_, i) =>
              actionable && i.status !== 'VERIFIED' && i.status !== 'WAIVED' ? (
                <PermissionGate anyOf={P.PREBOARDING_MANAGE}>
                  <Space>
                    {i.status === 'SUBMITTED' ? (
                      <Button size="small" type="primary" onClick={() => review.mutate({ item: i, action: 'verify' })}>
                        {t('action.verify')}
                      </Button>
                    ) : null}
                    {i.status === 'SUBMITTED' ? (
                      <Button size="small" danger onClick={() => setRejecting({ item: i, action: 'reject' })}>
                        {t('action.reject')}
                      </Button>
                    ) : null}
                    <Button size="small" onClick={() => setRejecting({ item: i, action: 'waive' })}>
                      {t('action.waive')}
                    </Button>
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <Modal
        open={rejecting !== null}
        title={rejecting ? t(`action.${rejecting.action}`) : ''}
        okButtonProps={{ disabled: !reason.trim(), loading: review.isPending }}
        onOk={() => rejecting && review.mutate({ item: rejecting.item, action: rejecting.action, reason })}
        onCancel={() => setRejecting(null)}
      >
        <Input.TextArea aria-label={t('field.reason')} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Modal>
    </Drawer>
  );
}
