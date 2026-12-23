import { useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Popconfirm, Select, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE } from '@/shared/format';
import type { ShiftSwap } from './api';
import { useMyShiftSwaps, useShiftSwapActions, useSwapCandidates } from './queries';
import { SwapTable } from './ShiftSwapsPage';
import { ROSTER_NS } from './i18n';

interface RequestForm {
  requesterDate: Dayjs;
  partnerDate: Dayjs;
  partnerEmploymentId: UUID;
  reason: string;
}

/**
 * "My shift swaps" (BR-ATT-019): ask a colleague of the same published roster to swap, answer a colleague's request,
 * cancel one's own pending request. The shift lead decides after the colleague accepted.
 */
export function MyShiftSwapsPage() {
  const { t } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const q = useMyShiftSwaps();
  const act = useShiftSwapActions();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<RequestForm>();
  const partnerDate = Form.useWatch('partnerDate', form);
  const candidates = useSwapCandidates(open && partnerDate ? partnerDate.format(ISO_DATE) : undefined);

  const run = async (p: Promise<unknown>, done: string) => {
    try {
      await p;
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  const actions = (s: ShiftSwap) => (
    <Space size={4}>
      {s.myRole === 'PARTNER' && s.status === 'PENDING_PARTNER' ? (
        <>
          <Button size="small" type="primary" onClick={() => run(act.accept.mutateAsync({ id: s.id }), t('my.accepted'))}>
            {t('my.accept')}
          </Button>
          <Button size="small" danger onClick={() => run(act.decline.mutateAsync({ id: s.id }), t('my.declined'))}>
            {t('my.decline')}
          </Button>
        </>
      ) : null}
      {s.myRole === 'REQUESTER' && (s.status === 'PENDING_PARTNER' || s.status === 'PENDING_APPROVAL') ? (
        <Popconfirm title={t('my.cancelConfirm')} onConfirm={() => run(act.cancel.mutateAsync(s.id), t('my.cancelled'))}>
          <Button size="small">{t('my.cancel')}</Button>
        </Popconfirm>
      ) : null}
    </Space>
  );

  return (
    <div>
      <PageHeader
        title={t('my.title')}
        subTitle={t('my.subtitle')}
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('my.request')}
          </Button>
        }
      />
      <SwapTable rows={q.data} loading={q.isLoading} error={q.error} actions={actions} />
      <Modal open={open} title={t('my.request')} okText={t('my.send')} onCancel={() => setOpen(false)} onOk={() => form.submit()} confirmLoading={act.request.isPending} destroyOnHidden>
        <Form<RequestForm>
          form={form}
          layout="vertical"
          onValuesChange={(changed: Partial<RequestForm>) => {
            if (changed.requesterDate && !form.getFieldValue('partnerDate')) form.setFieldsValue({ partnerDate: changed.requesterDate });
            if (changed.partnerDate) form.setFieldsValue({ partnerEmploymentId: undefined });
          }}
          onFinish={async (v) => {
            try {
              await act.request.mutateAsync({
                requesterDate: v.requesterDate.format(ISO_DATE),
                partnerDate: v.partnerDate.format(ISO_DATE),
                partnerEmploymentId: v.partnerEmploymentId,
                reason: v.reason,
              });
              setOpen(false);
              form.resetFields();
              fb.done(t('my.sent'));
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="requesterDate" label={t('my.myDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} aria-label={t('my.myDate')} disabledDate={(d) => d.isBefore(dayjs(), 'day')} />
          </Form.Item>
          <Form.Item name="partnerDate" label={t('my.partnerDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} aria-label={t('my.partnerDate')} disabledDate={(d) => d.isBefore(dayjs(), 'day')} />
          </Form.Item>
          <Form.Item name="partnerEmploymentId" label={t('my.colleague')} rules={[{ required: true }]}>
            <Select<UUID>
              aria-label={t('my.colleague')}
              loading={candidates.isFetching}
              notFoundContent={candidates.error ? t('my.noRoster') : undefined}
              options={(candidates.data ?? []).map((c) => ({
                value: c.employmentId,
                label: `${c.employeeLabel ?? c.employmentId.slice(-8)} · ${c.dayKind === 'WORK' ? (c.shiftCode ?? '') : t(`kind.${c.dayKind}`)}`,
              }))}
            />
          </Form.Item>
          <Form.Item name="reason" label={tc('field.reason')} rules={[{ required: true, max: 1000 }]}>
            <Input.TextArea aria-label={tc('field.reason')} rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
