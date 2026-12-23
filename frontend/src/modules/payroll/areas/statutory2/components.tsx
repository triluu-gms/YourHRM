import { Form, Input, Modal, Tag } from 'antd';
import { ProblemAlert } from '@/shared/components';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { S2_NS } from './i18n';

export const money = (v?: number | null) => (v == null ? null : formatMoney(v));
export const monthLabel = (iso?: string | null) => (iso ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : null);

const COLOURS: Record<string, string> = {
  DETECTED: 'orange',
  CONFIRMED: 'blue',
  DECLARED: 'green',
  DISMISSED: 'default',
  ACTIVE: 'green',
  CANCELLED: 'default',
  OPEN: 'orange',
  RECOVERED: 'green',
  WAIVED: 'default',
  PAID: 'green',
  PARTIAL: 'gold',
  UNPAID: 'red',
  OVERPAID: 'purple',
  NONE: 'default',
  PENDING: 'gold',
  SIGNED: 'green',
  UNSIGNED: 'default',
  FAILED: 'red',
  SENT: 'blue',
  ACCEPTED: 'green',
  REJECTED: 'red',
  ISSUED: 'blue',
  REPLACED: 'default',
  PAYMENT_MONTH: 'default',
  ORIGIN_MONTH: 'purple',
};

/** A status of this area, labelled `status.<code>`. */
export function S2Tag({ status }: { status?: string | null }) {
  const { t } = useTranslation(S2_NS);
  if (!status) return null;
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

/** Asks for a reason (dismiss, cancel, waive) before calling `onSubmit`. */
export function ReasonModal({
  title,
  open,
  onClose,
  onSubmit,
  error,
  submitting,
}: {
  title: string;
  open: boolean;
  onClose: () => void;
  onSubmit: (reason: string) => void;
  error?: unknown;
  submitting?: boolean;
}) {
  const { t } = useTranslation(S2_NS);
  const [form] = Form.useForm<{ reason: string }>();
  return (
    <Modal
      title={title}
      open={open}
      onCancel={onClose}
      okText={t('action.save')}
      confirmLoading={submitting}
      onOk={() => form.validateFields().then((v) => onSubmit(v.reason.trim()))}
      destroyOnHidden
    >
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
