import { useState } from 'react';
import { Alert, Button, Card, Form, InputNumber, Modal, Space, Tag, Tooltip, Typography } from 'antd';
import { EditOutlined, WarningOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import type { PurgeLogEntry, RetentionPolicy } from './api';
import { usePurgeLog, useRetentionPolicies, useUpdateRetention } from './queries';
import { AUDIT_NS } from './i18n';

/** The purge-log `categories` object (category → events) as short text. */
export function categoriesText(categories: Record<string, unknown> | null | undefined, label: (c: string) => string): string {
  if (!categories) return '';
  return Object.entries(categories)
    .map(([k, v]) => (typeof v === 'number' ? `${label(k)}: ${formatNumber(v)}` : label(k)))
    .join(' · ');
}

/**
 * Audit log retention (BR-CORE-094): per category, the legal floor from the legal parameter pack, the tenant's own
 * (longer) period and the effective one; plus the log of monthly partitions already purged. A category whose floor
 * is missing from the pack is never purged. Changing a period needs `core.audit_retention.update`.
 */
export function AuditRetentionPage() {
  const { t, i18n } = useTranslation(AUDIT_NS);
  const canEdit = usePermission(P.AUDIT_RETENTION_UPDATE);
  const policies = useRetentionPolicies();
  const purges = usePurgeLog();
  const [editing, setEditing] = useState<RetentionPolicy | null>(null);
  const english = i18n.language?.startsWith('en');
  const categoryLabel = (c: string) => t(`retention.category.${c}`, { defaultValue: c });
  const unresolved = (policies.data ?? []).filter((p) => !p.resolved);
  /** Years as shown in the table; `null` (no floor / no tenant value) is a dash. */
  const years = (n: number | null | undefined) => (n == null ? '—' : t('retention.years', { count: n }));

  return (
    <div>
      <PageHeader
        title={t('retention.title')}
        subTitle={t('retention.subtitle')}
        breadcrumb={[{ label: t('page.title'), to: '/core/audit' }, { label: t('retention.title') }]}
      />
      {unresolved.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('retention.unresolvedTitle')}
          description={unresolved.map((p) => categoryLabel(p.category)).join(', ')}
        />
      ) : null}
      <Card size="small" title={t('retention.policiesTitle')} style={{ marginBottom: 16 }}>
        <DataTable<RetentionPolicy>
          rowKey="category"
          data={policies.data}
          isLoading={policies.isLoading}
          error={policies.error}
          columns={[
            {
              title: t('retention.field.category'),
              dataIndex: 'category',
              render: (c: string, p) => (
                <Space direction="vertical" size={0}>
                  <span>{categoryLabel(c)}</span>
                  <Typography.Text type="secondary">
                    {(english ? p.descriptionEn : p.descriptionVi) ?? p.descriptionVi ?? ''}
                  </Typography.Text>
                </Space>
              ),
            },
            {
              title: t('retention.field.floor'),
              key: 'floor',
              render: (_, p) =>
                p.resolved ? (
                  <Tooltip title={`${p.floorKey}${p.floorPackVersion ? ` · ${p.floorPackVersion}` : ''}`}>
                    <span>{years(p.floorYears)}</span>
                  </Tooltip>
                ) : (
                  <Tooltip title={t('retention.unresolvedHint')}>
                    <Tag color="orange" icon={<WarningOutlined />}>
                      {t('retention.unresolved')}
                    </Tag>
                  </Tooltip>
                ),
            },
            { title: t('retention.field.tenant'), dataIndex: 'tenantYears', render: (n: number | null) => years(n) },
            {
              title: t('retention.field.effective'),
              dataIndex: 'effectiveYears',
              render: (n: number | null, p) => (p.resolved ? <b>{years(n)}</b> : t('retention.keptForever')),
            },
            {
              title: t('retention.field.updatedAt'),
              dataIndex: 'updatedAt',
              render: (at?: string | null) => formatDateTime(at),
            },
            {
              key: 'actions',
              render: (_, p) =>
                canEdit ? (
                  <Button
                    size="small"
                    icon={<EditOutlined />}
                    aria-label={t('retention.editLabel', { category: categoryLabel(p.category) })}
                    onClick={() => setEditing(p)}
                  >
                    {t('retention.edit')}
                  </Button>
                ) : null,
            },
          ]}
        />
      </Card>
      <Card size="small" title={t('retention.purgesTitle')}>
        <DataTable<PurgeLogEntry>
          data={purges.data}
          isLoading={purges.isLoading}
          error={purges.error}
          locale={{ emptyText: t('retention.noPurges') }}
          columns={[
            { title: t('retention.field.partition'), dataIndex: 'partitionName', render: (s: string) => <code>{s}</code> },
            {
              title: t('retention.field.period'),
              key: 'period',
              render: (_, e) => `${formatDate(e.periodFrom)} – ${formatDate(e.periodTo)}`,
            },
            { title: t('retention.field.eventCount'), dataIndex: 'eventCount', render: (n: number) => formatNumber(n) },
            {
              title: t('retention.field.seqRange'),
              key: 'seq',
              render: (_, e) => (e.minSeq == null ? '' : `${formatNumber(e.minSeq)} – ${formatNumber(e.maxSeq ?? null)}`),
            },
            {
              title: t('retention.field.categories'),
              dataIndex: 'categories',
              render: (c: Record<string, unknown>) => categoriesText(c, categoryLabel),
            },
            { title: t('retention.field.purgedAt'), dataIndex: 'purgedAt', render: (at: string) => formatDateTime(at) },
          ]}
        />
      </Card>
      {editing ? <EditRetentionModal policy={editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

function EditRetentionModal({ policy, onClose }: { policy: RetentionPolicy; onClose: () => void }) {
  const { t } = useTranslation(AUDIT_NS);
  const fb = useFeedback();
  const update = useUpdateRetention();
  const [form] = Form.useForm<{ years: number }>();
  const categoryLabel = t(`retention.category.${policy.category}`, { defaultValue: policy.category });

  const submit = async () => {
    // invalid fields are shown on the form itself
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    const value = values.years;
    try {
      await update.mutateAsync({ category: policy.category, years: value });
      fb.saved();
      onClose();
    } catch {
      // shown in the modal by ProblemAlert
    }
  };

  return (
    <Modal
      open
      title={t('retention.editTitle', { category: categoryLabel })}
      okText={t('retention.save')}
      onOk={() => void submit()}
      confirmLoading={update.isPending}
      onCancel={onClose}
      destroyOnHidden
    >
      {update.error ? <ProblemAlert error={update.error} style={{ marginBottom: 12 }} /> : null}
      {!policy.resolved ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('retention.unresolvedHint')} />
      ) : null}
      <Form form={form} layout="vertical" initialValues={{ years: policy.tenantYears ?? policy.floorYears ?? undefined }}>
        <Form.Item
          name="years"
          label={t('retention.field.years')}
          extra={policy.floorYears != null ? t('retention.floorHint', { count: policy.floorYears }) : undefined}
          rules={[{ required: true, message: t('retention.yearsRequired') }]}
        >
          <InputNumber min={1} max={100} precision={0} style={{ width: 160 }} aria-label={t('retention.field.years')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
