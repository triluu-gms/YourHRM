import { Form, Input, Tag } from 'antd';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { FormDrawer } from '@/shared/components';
import { DISCIPLINE_NS } from './i18n';

const COLOR: Record<string, string> = {
  OPEN: 'blue',
  HEARING: 'gold',
  PENDING_APPROVAL: 'orange',
  DECIDED: 'red',
  EXPUNGED: 'green',
  CANCELLED: 'default',
  ACTIVE: 'orange',
  ENDED: 'default',
  DRAFT: 'default',
  APPROVED: 'green',
  PAID: 'blue',
};

/** Status tag for cases, suspensions, liabilities and rewards (`people-discipline:status.*`). */
export function DisciplineStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(DISCIPLINE_NS);
  return <Tag color={COLOR[status]}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

/** Drawer asking for a mandatory reason (cancel a case / liability, early expungement). */
export function ReasonDrawer({
  open,
  title,
  label,
  onClose,
  onSubmit,
  submitting,
  error,
  hint,
}: {
  open: boolean;
  title: ReactNode;
  label: ReactNode;
  onClose: () => void;
  onSubmit: (reason: string) => void;
  submitting?: boolean;
  error?: unknown;
  hint?: ReactNode;
}) {
  const [form] = Form.useForm<{ reason: string }>();
  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={title}
      submitting={submitting}
      error={error}
      onSubmit={() => void form.validateFields().then((v) => onSubmit(v.reason.trim()))}
    >
      {hint ? <p>{hint}</p> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={label} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** Signatory of the numbered decision (Core numbering issues the number). */
export function SignatoryFields() {
  const { t } = useTranslation(DISCIPLINE_NS);
  return (
    <>
      <Form.Item name="signatoryName" label={t('field.signatoryName')}>
        <Input />
      </Form.Item>
      <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')}>
        <Input />
      </Form.Item>
    </>
  );
}
