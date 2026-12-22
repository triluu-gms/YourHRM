import { useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Select, Table } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { COST_CATEGORIES, type Cost, type CostCommand } from './api';
import { useCostActions, useCosts } from './queries';
import { CodeTag, NS, ReasonButton } from './components';
import { OpeningPicker } from './OpeningPicker';

interface CostForm extends Omit<CostCommand, 'incurredOn'> {
  incurredOn: dayjs.Dayjs;
}

/** `/recruitment/costs`: recruitment cost records in VND (BR-REC-058). */
export function CostsPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const costs = useCosts({});
  const actions = useCostActions();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<CostForm>();

  return (
    <div>
      <PageHeader
        title={t('costs.title')}
        subTitle={t('costs.subTitle')}
        extra={
          <PermissionGate anyOf={P.COST_UPDATE}>
            <Button type="primary" onClick={() => setOpen(true)}>
              {t('costs.create')}
            </Button>
          </PermissionGate>
        }
      />
      {costs.error ? <ProblemAlert error={costs.error} style={{ marginBottom: 12 }} /> : null}
      <Table<Cost>
        rowKey="id"
        size="middle"
        loading={costs.isLoading}
        dataSource={costs.data ?? []}
        scroll={{ x: 'max-content' }}
        columns={[
          { title: t('costs.incurredOn'), render: (_, c) => formatDate(c.incurredOn) },
          { title: t('costs.category'), render: (_, c) => t(`category.${c.category}`, { defaultValue: c.category }) },
          { title: t('common.amount'), align: 'right', render: (_, c) => formatMoney(c.amount, c.currencyCode) },
          { title: t('costs.channel'), render: (_, c) => c.sourceChannel ?? '' },
          { title: t('costs.vendor'), render: (_, c) => c.vendorName ?? '' },
          { title: t('costs.description'), render: (_, c) => c.description ?? c.voidReason ?? '' },
          { title: t('common.status'), render: (_, c) => <CodeTag group="costStatus" code={c.status} /> },
          {
            title: t('common.actions'),
            render: (_, c) =>
              c.status === 'ACTIVE' && c.category !== 'REFERRAL_BONUS' ? (
                <PermissionGate anyOf={P.COST_UPDATE}>
                  <ReasonButton
                    size="small"
                    danger
                    label={t('costs.void')}
                    onConfirm={(reason) =>
                      actions.void.mutateAsync({ id: c.id, reason }).then(() => feedback.done(t('costs.voided'))).catch(feedback.failed)
                    }
                  />
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('costs.create')}
        submitting={actions.create.isPending}
        error={actions.create.error}
        onSubmit={() =>
          form.validateFields().then((v) =>
            actions.create
              .mutateAsync({
                ...v,
                incurredOn: v.incurredOn.format(ISO_DATE),
                jobOpeningId: v.jobOpeningId || null,
              })
              .then(() => {
                feedback.created();
                setOpen(false);
                form.resetFields();
              }),
          ).catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical" initialValues={{ incurredOn: dayjs(), category: 'JOB_BOARD' }}>
          <Form.Item name="category" label={t('costs.category')} rules={[{ required: true }]}>
            <Select options={COST_CATEGORIES.map((c) => ({ value: c, label: t(`category.${c}`) }))} />
          </Form.Item>
          <Form.Item name="amount" label={t('common.amount')} rules={[{ required: true }]}>
            <InputNumber min={0} step={100000} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="incurredOn" label={t('costs.incurredOn')} rules={[{ required: true }]}>
            <DatePicker />
          </Form.Item>
          <Form.Item name="jobOpeningId" label={t('my.openingId')}>
            <OpeningPicker source="all" />
          </Form.Item>
          <Form.Item name="sourceChannel" label={t('costs.channel')}>
            <Input />
          </Form.Item>
          <Form.Item name="vendorName" label={t('costs.vendor')}>
            <Input />
          </Form.Item>
          <Form.Item name="description" label={t('costs.description')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
