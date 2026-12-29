import { useState } from 'react';
import { Button, Card, Descriptions, Form, Segmented, Space, Statistic, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { GradeName, LegalEntityName, OrgUnitName, OrgUnitSelect, GradeSelect, JobTitleSelect, LocationSelect } from '../../common';
import { isActive, type ItemStatus, type ItemView, type TemplateKey } from './api';
import { BatchProgress, BatchStatusTag } from './MassChangesPage';
import { useBatch, useBatchAction, useFixItem, useItems, useSkipItem } from './queries';
import './i18n';

const ITEM_COLOR: Record<ItemStatus, string> = { PENDING: 'default', APPLIED: 'green', FAILED: 'red', SKIPPED: 'default' };

/** One batch: progress (polled while it runs), the per-row error list, fix / skip / re-run (NFR-PPL-004). */
export function MassChangeDetailPage({ batchId }: { batchId: UUID }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const batch = useBatch(batchId);
  const [filter, setFilter] = useState<ItemStatus | 'ALL'>('ALL');
  const running = !!batch.data && isActive(batch.data.status);
  const items = useItems(batchId, filter === 'ALL' ? undefined : filter, running);
  const action = useBatchAction();
  const skip = useSkipItem();
  const [fixing, setFixing] = useState<ItemView | null>(null);
  const b = batch.data;

  const run = async (a: 'submit' | 'cancel' | 'rerun', done: string) => {
    try {
      await action.mutateAsync({ id: batchId, action: a });
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  if (batch.error) return <ProblemAlert error={batch.error} />;
  if (!b) return null;
  const isMass = b.kind === 'MASS_CHANGE';
  return (
    <div>
      <PageHeader
        title={b.title}
        breadcrumb={[{ label: t('massChange.title'), to: '/people/mass-changes' }, { label: b.title }]}
        extra={
          <Space>
            {isMass && b.status === 'DRAFT' ? (
              <Button type="primary" loading={action.isPending} onClick={() => void run('submit', t('massChange.submitted'))}>
                {t('massChange.submit')}
              </Button>
            ) : null}
            {isMass && (b.status === 'DRAFT' || b.status === 'PENDING_APPROVAL') ? (
              <ConfirmButton title={t('massChange.cancelConfirm')} onConfirm={() => run('cancel', t('massChange.statuses.CANCELLED'))}>
                {t('massChange.cancel')}
              </ConfirmButton>
            ) : null}
            {b.status === 'COMPLETED_WITH_ERRORS' ? (
              <Button loading={action.isPending} onClick={() => void run('rerun', t('massChange.rerunStarted'))}>
                {t('massChange.rerun')}
              </Button>
            ) : null}
          </Space>
        }
      />
      <Card style={{ marginBottom: 16 }}>
        <Descriptions size="small" column={3}>
          <Descriptions.Item label={t('common.status')}>
            <BatchStatusTag status={b.status} />
          </Descriptions.Item>
          <Descriptions.Item label={t('massChange.reasonCode')}>{b.reasonCode}</Descriptions.Item>
          <Descriptions.Item label={t('common.effectiveDate')}>{formatDate(b.effectiveDate)}</Descriptions.Item>
          {b.legalEntityId ? (
            <Descriptions.Item label={t('common.legalEntity')}>
              <LegalEntityName id={b.legalEntityId} />
            </Descriptions.Item>
          ) : null}
          {b.reorgPackageCode ? <Descriptions.Item label={t('massChange.reorgPackage')}>{b.reorgPackageCode}</Descriptions.Item> : null}
          {b.template.orgUnitId ? (
            <Descriptions.Item label={t('common.orgUnit')}>
              <OrgUnitName id={b.template.orgUnitId} />
            </Descriptions.Item>
          ) : null}
          {b.template.gradeId ? (
            <Descriptions.Item label={t('common.grade')}>
              <GradeName id={b.template.gradeId} />
            </Descriptions.Item>
          ) : null}
          <Descriptions.Item label={t('massChange.runCount')}>{b.runCount}</Descriptions.Item>
          {b.finishedAt ? <Descriptions.Item label={t('common.to')}>{formatDateTime(b.finishedAt)}</Descriptions.Item> : null}
        </Descriptions>
        <Space size="large" style={{ marginTop: 12 }} wrap>
          <Statistic title={t('massChange.total')} value={b.total} />
          <Statistic title={t('massChange.applied')} value={b.applied} />
          <Statistic title={t('massChange.failed')} value={b.failed} valueStyle={b.failed ? { color: '#cf1322' } : undefined} />
          <Statistic title={t('massChange.skipped')} value={b.skipped} />
          <Statistic title={t('massChange.pending')} value={b.pending} />
          <BatchProgress b={b} />
        </Space>
      </Card>
      <Segmented<ItemStatus | 'ALL'>
        value={filter}
        onChange={setFilter}
        style={{ marginBottom: 12 }}
        options={[
          { value: 'ALL', label: t('massChange.allItems') },
          ...(['FAILED', 'APPLIED', 'PENDING', 'SKIPPED'] as const).map((s) => ({ value: s, label: t(`massChange.itemStatuses.${s}`) })),
        ]}
      />
      <DataTable<ItemView>
        data={items.data}
        isLoading={items.isLoading}
        error={items.error}
        columns={[
          {
            title: t('common.employee'),
            key: 'employee',
            render: (_, i) => (
              <Link to="/people/employees/$employmentId" params={{ employmentId: i.employmentId }}>
                {i.employeeNo} – {i.fullName}
              </Link>
            ),
          },
          { title: t('common.status'), dataIndex: 'status', render: (s: ItemStatus) => <Tag color={ITEM_COLOR[s]}>{t(`massChange.itemStatuses.${s}`)}</Tag> },
          {
            title: t('massChange.error'),
            key: 'error',
            render: (_, i) => (i.errorCode ? t(`common:error.${i.errorCode}`, { defaultValue: i.errorMessage ?? i.errorCode }) : null),
          },
          { title: t('massChange.decisionNo'), dataIndex: 'decisionNo', render: (v: string | null) => v ?? '—' },
          { title: t('massChange.attempts'), dataIndex: 'attempts', align: 'right' },
          {
            title: t('common.actions'),
            key: 'actions',
            render: (_, i) =>
              i.status === 'FAILED' && !running ? (
                <Space size={0}>
                  <Button type="link" size="small" onClick={() => setFixing(i)}>
                    {t('massChange.fix')}
                  </Button>
                  <ConfirmButton
                    type="link"
                    size="small"
                    title={t('massChange.skipConfirm')}
                    onConfirm={async () => {
                      try {
                        await skip.mutateAsync({ id: batchId, itemId: i.id });
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('massChange.skip')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
      />
      <FixDrawer batchId={batchId} item={fixing} onClose={() => setFixing(null)} />
    </div>
  );
}

function FixDrawer({ batchId, item, onClose }: { batchId: UUID; item: ItemView | null; onClose: () => void }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const [form] = Form.useForm<Partial<Record<TemplateKey, UUID>>>();
  const fix = useFixItem();
  const submit = async () => {
    if (!item) return;
    const v = form.getFieldsValue();
    const target: Partial<Record<TemplateKey, UUID>> = {};
    for (const [k, val] of Object.entries(v)) if (val) target[k as TemplateKey] = val;
    try {
      await fix.mutateAsync({ id: batchId, itemId: item.id, target });
      fb.done(t('massChange.fixed'));
      form.resetFields();
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <FormDrawer
      open={item !== null}
      onClose={onClose}
      title={t('massChange.fixTitle')}
      onSubmit={() => void submit()}
      submitting={fix.isPending}
      error={fix.error}
      width={440}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="orgUnitId" label={t('common.orgUnit')}>
          <OrgUnitSelect />
        </Form.Item>
        <Form.Item name="jobTitleId" label={t('common.jobTitle')}>
          <JobTitleSelect />
        </Form.Item>
        <Form.Item name="gradeId" label={t('common.grade')}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name="locationId" label={t('common.location')}>
          <LocationSelect />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
