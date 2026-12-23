import { useState } from 'react';
import { Button, DatePicker, Form, Input, Progress, Select, Tag } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { UUID } from '@/shared/api';
import type { Dayjs } from 'dayjs';
import {
  EmployeeSelect,
  GradeSelect,
  JobTitleSelect,
  LegalEntityName,
  LocationSelect,
  OrgUnitSelect,
  CostCentreSelect,
  blankToNull,
  toIsoDate,
} from '../../common';
import { useChangeReasons } from '../employment/queries';
import { TEMPLATE_KEYS, type BatchStatus, type BatchView, type TemplateKey } from './api';
import { useBatches, useCreateBatch } from './queries';
import './i18n';

const STATUS_COLOR: Record<BatchStatus, string> = {
  DRAFT: 'default',
  PENDING_APPROVAL: 'gold',
  APPROVED: 'blue',
  RUNNING: 'processing',
  COMPLETED: 'green',
  COMPLETED_WITH_ERRORS: 'orange',
  REJECTED: 'red',
  CANCELLED: 'default',
};

export function BatchStatusTag({ status }: { status: BatchStatus }) {
  const { t } = useTranslation('people-org');
  return <Tag color={STATUS_COLOR[status]}>{t(`massChange.statuses.${status}`)}</Tag>;
}

/** Share of the rows already processed (applied, failed or skipped). */
export function BatchProgress({ b }: { b: BatchView }) {
  const done = b.applied + b.failed + b.skipped;
  const pct = b.total ? Math.round((done * 100) / b.total) : 0;
  return <Progress percent={pct} size="small" status={b.failed ? 'exception' : pct === 100 ? 'success' : 'active'} style={{ minWidth: 140 }} />;
}

/** BR-PPL-036 / 039: mass changes and reorg runs, newest first. */
export function MassChangesPage() {
  const { t } = useTranslation('people-org');
  const query = useBatches();
  const [creating, setCreating] = useState(false);
  return (
    <div>
      <PageHeader
        title={t('massChange.title')}
        subTitle={t('massChange.intro')}
        extra={
          <Button type="primary" onClick={() => setCreating(true)}>
            {t('massChange.new')}
          </Button>
        }
      />
      <DataTable<BatchView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('massChange.empty') }}
        columns={[
          {
            title: t('common.title'),
            dataIndex: 'title',
            render: (v: string, b) => (
              <Link to="/people/mass-changes/$batchId" params={{ batchId: b.id }}>
                {v}
              </Link>
            ),
          },
          { title: '', dataIndex: 'kind', render: (k: BatchView['kind']) => t(`massChange.kinds.${k}`) },
          { title: t('common.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID | null) => <LegalEntityName id={id} /> },
          { title: t('common.effectiveDate'), dataIndex: 'effectiveDate', render: (v: string) => formatDate(v) },
          { title: t('common.status'), dataIndex: 'status', render: (s: BatchStatus) => <BatchStatusTag status={s} /> },
          { title: t('massChange.total'), dataIndex: 'total', align: 'right' },
          { title: t('massChange.progress'), key: 'progress', render: (_, b) => <BatchProgress b={b} /> },
        ]}
      />
      <CreateDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface CreateValues {
  title: string;
  reasonCode: string;
  effectiveDate: Dayjs;
  employmentIds?: UUID[];
  orgUnitIds?: UUID[];
  signatoryName?: string;
  signatoryTitle?: string;
  comment?: string;
  template: Partial<Record<TemplateKey, UUID | null>>;
}

function CreateDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation('people-org');
  const fb = useFeedback();
  const navigate = useNavigate();
  const [form] = Form.useForm<CreateValues>();
  const create = useCreateBatch();
  const reasons = useChangeReasons(open);
  const options = (reasons.data ?? [])
    .filter((r) => r.active && !r.phase2 && r.assignmentType === 'PRIMARY')
    .map((r) => ({ value: r.code, label: i18n.language === 'en' && r.nameEn ? r.nameEn : r.nameVi }));

  const submit = async () => {
    let v: CreateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (!v.employmentIds?.length && !v.orgUnitIds?.length) {
      form.setFields([{ name: 'employmentIds', errors: [t('massChange.selectionRequired')] }]);
      return;
    }
    const template: Partial<Record<TemplateKey, UUID>> = {};
    for (const k of TEMPLATE_KEYS) {
      const val = v.template?.[k];
      if (val) template[k] = val;
    }
    try {
      const b = await create.mutateAsync({
        ...blankToNull({ signatoryName: v.signatoryName, signatoryTitle: v.signatoryTitle, comment: v.comment }),
        title: v.title.trim(),
        reasonCode: v.reasonCode,
        effectiveDate: toIsoDate(v.effectiveDate)!,
        template,
        employmentIds: v.employmentIds ?? [],
        orgUnitIds: v.orgUnitIds ?? [],
      });
      fb.done(t('massChange.created'));
      form.resetFields();
      onClose();
      void navigate({ to: '/people/mass-changes/$batchId', params: { batchId: b.id } });
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('massChange.new')}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={create.error}
      submitLabel={t('massChange.create')}
      width={560}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="title" label={t('common.title')} rules={[{ required: true, whitespace: true }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="reasonCode" label={t('massChange.reasonCode')} rules={[{ required: true }]}>
          <Select options={options} loading={reasons.isLoading} />
        </Form.Item>
        <Form.Item name="effectiveDate" label={t('common.effectiveDate')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="employmentIds" label={t('massChange.employees')}>
          <EmployeeSelect mode="multiple" />
        </Form.Item>
        <Form.Item name="orgUnitIds" label={t('massChange.orgUnits')}>
          <OrgUnitSelect mode="multiple" />
        </Form.Item>
        <div style={{ fontWeight: 500, margin: '8px 0' }}>{t('massChange.changes')}</div>
        <Form.Item name={['template', 'orgUnitId']} label={t('common.orgUnit')}>
          <OrgUnitSelect />
        </Form.Item>
        <Form.Item name={['template', 'jobTitleId']} label={t('common.jobTitle')}>
          <JobTitleSelect />
        </Form.Item>
        <Form.Item name={['template', 'gradeId']} label={t('common.grade')}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name={['template', 'managerEmploymentId']} label={t('common.manager')}>
          <EmployeeSelect />
        </Form.Item>
        <Form.Item name={['template', 'locationId']} label={t('common.location')}>
          <LocationSelect />
        </Form.Item>
        <Form.Item name={['template', 'costCentreId']} label={t('common.costCentre')}>
          <CostCentreSelect />
        </Form.Item>
        <Form.Item name="signatoryName" label={t('massChange.signatoryName')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="signatoryTitle" label={t('massChange.signatoryTitle')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="comment" label={t('common.comment')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
