import { useState } from 'react';
import { Button, Form, Input, Table } from 'antd';
import { useTranslation } from 'react-i18next';
import { FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney } from '@/shared/format';
import type { MyReferral, SubmitReferral } from './api';
import { useMyReferrals, useSubmitReferral } from './queries';
import { CodeTag, NS } from './components';
import { OpeningPicker } from './OpeningPicker';

/**
 * `/recruitment/my-referrals` (ESS): the employee refers someone for an opening and follows a coarse stage only
 * (BR-REC-055/056); the referred person is asked for consent before anything is processed.
 */
export function MyReferralsPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const mine = useMyReferrals();
  const submit = useSubmitReferral();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<SubmitReferral>();

  return (
    <div>
      <PageHeader
        title={t('my.title')}
        subTitle={t('my.subTitle')}
        extra={
          <Button type="primary" onClick={() => setOpen(true)}>
            {t('my.submit')}
          </Button>
        }
      />
      {mine.error ? <ProblemAlert error={mine.error} style={{ marginBottom: 12 }} /> : null}
      <Table<MyReferral>
        rowKey="id"
        size="middle"
        loading={mine.isLoading}
        dataSource={mine.data ?? []}
        columns={[
          { title: t('common.candidate'), dataIndex: 'candidateName' },
          { title: t('common.opening'), dataIndex: 'openingTitle' },
          { title: t('common.date'), render: (_, r) => formatDateTime(r.submittedAt) },
          { title: t('my.stage'), render: (_, r) => <CodeTag group="stage" code={r.stage} /> },
          { title: t('referrals.bonus'), render: (_, r) => (r.bonusAmount != null ? formatMoney(r.bonusAmount) : '') },
        ]}
      />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('my.submit')}
        submitting={submit.isPending}
        error={submit.error}
        onSubmit={() =>
          form.validateFields().then((v) =>
            submit.mutateAsync(v).then(() => {
              feedback.done(t('my.submitted'));
              setOpen(false);
              form.resetFields();
            }),
          ).catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="jobOpeningId" label={t('my.openingId')} rules={[{ required: true }]}>
            <OpeningPicker source="internal" />
          </Form.Item>
          <Form.Item name="fullName" label={t('my.fullName')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item
            name="email"
            label={t('my.email')}
            dependencies={['phone']}
            rules={[
              { type: 'email' },
              ({ getFieldValue }) => ({
                validator: (_, value) =>
                  value || getFieldValue('phone') ? Promise.resolve() : Promise.reject(new Error(t('my.contactRequired'))),
              }),
            ]}
          >
            <Input />
          </Form.Item>
          <Form.Item name="phone" label={t('my.phone')}>
            <Input />
          </Form.Item>
          <Form.Item name="relationshipCode" label={t('my.relationship')}>
            <Input />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
