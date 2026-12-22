import { useState } from 'react';
import { Button, DatePicker, Form, Input, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from '@tanstack/react-router';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { CorePermissions as P } from '../../../permissions';
import { LegalEntitySelect } from '../widgets';
import { REORG_CODE_PATTERN, type ReorgPackage } from './api';
import { useCreateReorgPackage, useReorgPackages } from './queries';
import { ReorgStatusTag } from './widgets';
import { REORG_NS } from './i18n';

const STATUSES = [
  'DRAFT',
  'PENDING_APPROVAL',
  'SCHEDULED',
  'ACTIVATING',
  'ACTIVE',
  'ACTIVATED_WITH_ERRORS',
  'REJECTED',
  'CANCELLED',
];

/** Restructuring packages (BR-CORE-013): the list, newest first, and a new draft. */
export function ReorgPackagesPage() {
  const { t } = useTranslation(REORG_NS);
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>();
  const [creating, setCreating] = useState(false);
  const query = useReorgPackages(status);

  return (
    <div>
      <PageHeader title={t('list.title')} subTitle={t('list.subtitle')} />
      <Space wrap style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <Select
          allowClear
          style={{ width: 220 }}
          placeholder={t('list.allStatuses')}
          aria-label={t('field.status')}
          value={status}
          onChange={setStatus}
          options={STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
        <PermissionGate anyOf={P.REORG_MANAGE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
            {t('list.create')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<ReorgPackage>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('list.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, row) => (
              <Link to="/core/reorg-packages/$packageId" params={{ packageId: row.id }}>
                {code}
              </Link>
            ),
          },
          { title: t('field.name'), dataIndex: 'name' },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityCode' },
          {
            title: t('field.effectiveDate'),
            key: 'eff',
            render: (_: unknown, row) => (
              <Space>
                {formatDate(row.effectiveDate)}
                {row.retro ? <Tag color="orange">{t('field.retro')}</Tag> : null}
              </Space>
            ),
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ReorgStatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <CreatePackageDrawer
          onClose={() => setCreating(false)}
          onCreated={(id) => void navigate({ to: '/core/reorg-packages/$packageId', params: { packageId: id } })}
        />
      ) : null}
    </div>
  );
}

interface Values {
  code: string;
  name: string;
  description?: string;
  effectiveDate: Dayjs;
  legalEntityId: UUID;
}

function CreatePackageDrawer({ onClose, onCreated }: { onClose: () => void; onCreated: (id: UUID) => void }) {
  const { t } = useTranslation(REORG_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const create = useCreateReorgPackage();
  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const created = await create.mutateAsync({
        code: v.code.trim(),
        name: v.name.trim(),
        description: v.description?.trim() || null,
        effectiveDate: v.effectiveDate.format(ISO_DATE),
        legalEntityId: v.legalEntityId,
      });
      fb.created();
      onClose();
      onCreated(created.id);
    } catch {
      // shown by the drawer's problem alert
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={t('list.create')}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={create.error}
      width={520}
    >
      <Form<Values> form={form} layout="vertical" initialValues={{ effectiveDate: dayjs().add(1, 'month').startOf('month') }}>
        <Form.Item
          name="code"
          label={t('field.code')}
          rules={[
            { required: true, whitespace: true, message: t('validation.codeRequired') },
            { pattern: REORG_CODE_PATTERN, message: t('validation.codeInvalid') },
          ]}
        >
          <Input maxLength={40} />
        </Form.Item>
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: t('validation.nameRequired') }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: t('validation.legalEntityRequired') }]}>
          <LegalEntitySelect />
        </Form.Item>
        <Form.Item name="effectiveDate" label={t('field.effectiveDate')} rules={[{ required: true, message: t('validation.dateRequired') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="description" label={t('field.description')}>
          <Input.TextArea rows={3} maxLength={2000} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
