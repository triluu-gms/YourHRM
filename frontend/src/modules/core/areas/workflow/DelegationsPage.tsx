import { useEffect, useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, Select, Space, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, UserLookupPicker, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, localizedName } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { myDelegationsQuery, processTypesQuery, tasksQuery, useCreateDelegation, useRevokeDelegation } from './queries';
import { WorkflowStatusTag } from './common';
import type { DelegationView } from './api';
import './i18n';

/**
 * My approval delegations (BR-CORE-055): while I am away a colleague approves on my behalf for a period, for
 * every process type or some; tasks already waiting can move too. Revoking gives the still-pending tasks back.
 */
export function DelegationsPage() {
  const { t, i18n } = useTranslation('core-workflow');
  const fb = useFeedback();
  const [creating, setCreating] = useState(false);
  const list = useQuery(myDelegationsQuery);
  const revoke = useRevokeDelegation();
  const canListTypes = usePermission(P.WORKFLOW_DEFINITION_VIEW);
  const processTypes = useQuery({ ...processTypesQuery, enabled: canListTypes });
  const typeName = (code: string) => {
    const pt = processTypes.data?.find((p) => p.code === code);
    return pt ? localizedName({ nameVi: pt.nameVi, nameEn: pt.nameEn }, i18n.language) || code : code;
  };

  return (
    <div>
      <PageHeader
        title={t('delegation.title')}
        subTitle={t('delegation.subtitle')}
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
            {t('delegation.new')}
          </Button>
        }
      />
      <DataTable<DelegationView>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        rowKey="id"
        locale={{ emptyText: t('delegation.empty') }}
        columns={[
          {
            title: t('delegation.delegate'),
            key: 'delegate',
            render: (_, d) => (
              <Space direction="vertical" size={0}>
                <Typography.Text strong>{d.delegateName ?? d.delegateUserId}</Typography.Text>
                {d.source === 'ADMIN' ? <Typography.Text type="secondary">{t('delegation.byAdmin')}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: t('delegation.period'),
            key: 'period',
            render: (_, d) =>
              // validTo is exclusive: show the last day covered
              `${formatDate(d.validFrom)} – ${d.validTo ? formatDate(dayjs(d.validTo).subtract(1, 'day').format(ISO_DATE)) : t('delegation.openEnded')}`,
          },
          {
            title: t('delegation.processTypes'),
            key: 'types',
            render: (_, d) =>
              d.processTypeCodes?.length ? (
                <Space size={[4, 4]} wrap>
                  {d.processTypeCodes.map((c) => (
                    <Tag key={c}>{typeName(c)}</Tag>
                  ))}
                </Space>
              ) : (
                t('delegation.allTypes')
              ),
          },
          { title: t('delegation.includePending'), key: 'pending', render: (_, d) => (d.includePending ? t('designer.yes') : t('designer.no')) },
          { title: t('delegation.reason'), key: 'reason', render: (_, d) => d.reason ?? '—' },
          {
            title: t('definitions.status'),
            key: 'status',
            render: (_, d) => (
              <Space size={4} wrap>
                <WorkflowStatusTag status={d.status} />
                {d.current ? <Tag color="green">{t('delegation.inEffect')}</Tag> : null}
              </Space>
            ),
          },
          {
            title: '',
            key: 'actions',
            render: (_, d) =>
              d.status === 'ACTIVE' ? (
                <ConfirmButton
                  size="small"
                  danger
                  description={t('delegation.revokeConfirm')}
                  loading={revoke.isPending && revoke.variables === d.id}
                  aria-label={t('delegation.revokeFor', { name: d.delegateName ?? '' })}
                  onConfirm={async () => {
                    try {
                      await revoke.mutateAsync(d.id);
                      fb.done(t('delegation.revoked'));
                    } catch (error) {
                      fb.failed(error);
                    }
                  }}
                >
                  {t('delegation.revoke')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
      <CreateDelegationDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface FormValues {
  delegateUserId: UUID;
  period: [Dayjs, Dayjs | null];
  processTypeCodes?: string[];
  includePending: boolean;
  reason?: string;
}

function CreateDelegationDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation('core-workflow');
  const fb = useFeedback();
  const [form] = Form.useForm<FormValues>();
  const create = useCreateDelegation();
  const canListTypes = usePermission(P.WORKFLOW_DEFINITION_VIEW);
  const processTypes = useQuery({ ...processTypesQuery, enabled: open && canListTypes });
  // without the catalogue permission, offer the process types of my own inbox
  const myTasks = useQuery({ ...tasksQuery(), enabled: open && !canListTypes });
  const options = canListTypes
    ? (processTypes.data ?? []).map((p) => ({ value: p.code, label: localizedName({ nameVi: p.nameVi, nameEn: p.nameEn }, i18n.language) || p.code }))
    : [...new Map((myTasks.data ?? []).map((x) => [x.processTypeCode, x])).values()].map((x) => ({
        value: x.processTypeCode,
        label: localizedName({ nameVi: x.processNameVi, nameEn: x.processNameEn }, i18n.language) || x.processTypeCode,
      }));

  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue({ period: [dayjs(), null], includePending: true });
      create.reset();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const submit = async () => {
    let v: FormValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const [from, to] = v.period;
    try {
      await create.mutateAsync({
        delegateUserId: v.delegateUserId,
        processTypeCodes: v.processTypeCodes?.length ? v.processTypeCodes : null,
        includePending: v.includePending,
        validFrom: from.format(ISO_DATE),
        // the picker's end day is the last day covered; the API end is exclusive
        validTo: to ? to.add(1, 'day').format(ISO_DATE) : null,
        reason: v.reason?.trim() || null,
      });
      fb.done(t('delegation.created'));
      onClose();
    } catch {
      /* FormDrawer shows the problem */
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('delegation.new')}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={create.error}
      submitLabel={t('delegation.create')}
    >
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('delegation.hint')} />
      <Form<FormValues> form={form} layout="vertical" requiredMark="optional">
        <Form.Item name="delegateUserId" label={t('delegation.delegate')} rules={[{ required: true, message: t('delegation.delegateRequired') }]}>
          {/* CORE-P2-41: any user may delegate, so the picker uses the open lookup, not GET /core/users */}
          <UserLookupPicker />
        </Form.Item>
        <Form.Item
          name="period"
          label={t('delegation.period')}
          extra={t('delegation.periodHint')}
          rules={[{ required: true, message: t('delegation.periodRequired') }]}
        >
          <DatePicker.RangePicker
            format={DATE_FORMAT}
            allowEmpty={[false, true]}
            disabledDate={(d) => d.isBefore(dayjs(), 'day')}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item name="processTypeCodes" label={t('delegation.processTypes')} extra={t('delegation.processTypesHint')}>
          <Select mode="multiple" allowClear options={options} placeholder={t('delegation.allTypes')} />
        </Form.Item>
        <Form.Item name="includePending" valuePropName="checked">
          <Checkbox>{t('delegation.includePendingLabel')}</Checkbox>
        </Form.Item>
        <Form.Item name="reason" label={t('delegation.reason')}>
          <Input.TextArea rows={2} maxLength={1000} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
