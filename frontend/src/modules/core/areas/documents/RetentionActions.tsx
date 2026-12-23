import { Alert, DatePicker, Form, Input, Modal, Radio } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE } from '@/shared/format';
import { useLegalHold, useSetRetentionAnchor } from './queries';
import { DOCUMENTS_NS } from './i18n';

interface HoldValues {
  mode: 'hold' | 'release';
  reason: string;
}

/**
 * Places a document on legal hold or releases it (BR-CORE-104); a reason is always required and audited. A document
 * on hold is never archived or purged by the retention job. Needs `core.document_retention.manage`.
 * `onHold` fixes the action when the caller knows the current state; otherwise the user chooses.
 */
export function LegalHoldModal({
  documentId,
  title,
  onHold,
  onClose,
}: {
  documentId: UUID;
  title: string;
  onHold?: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const hold = useLegalHold();
  const [form] = Form.useForm<HoldValues>();
  const mode = Form.useWatch('mode', form) ?? (onHold ? 'release' : 'hold');

  const submit = async () => {
    // invalid fields are shown on the form itself
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await hold.mutateAsync({ documentId, reason: v.reason.trim(), release: v.mode === 'release' });
      fb.done(v.mode === 'release' ? t('retention.released') : t('retention.held'));
      onClose();
    } catch {
      // shown in the modal by ProblemAlert
    }
  };

  return (
    <Modal
      open
      title={t('retention.holdTitle', { title })}
      okText={mode === 'release' ? t('retention.releaseOk') : t('retention.holdOk')}
      onOk={() => void submit()}
      confirmLoading={hold.isPending}
      onCancel={onClose}
      destroyOnHidden
    >
      {hold.error ? <ProblemAlert error={hold.error} style={{ marginBottom: 12 }} /> : null}
      <Form<HoldValues> form={form} layout="vertical" initialValues={{ mode: onHold ? 'release' : 'hold', reason: '' }}>
        <Form.Item name="mode" hidden={onHold !== undefined}>
          <Radio.Group
            options={[
              { value: 'hold', label: t('retention.placeHold') },
              { value: 'release', label: t('retention.releaseHold') },
            ]}
          />
        </Form.Item>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={mode === 'release' ? t('retention.releaseHint') : t('retention.holdHint')}
        />
        <Form.Item
          name="reason"
          label={t('retention.field.reason')}
          rules={[{ required: true, whitespace: true, message: t('retention.reasonRequired') }]}
        >
          <Input.TextArea rows={3} maxLength={500} aria-label={t('retention.field.reason')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Sets the event date the retention period of an EVENT_DATE class counts from (empty = not known yet). */
export function RetentionAnchorModal({
  documentId,
  title,
  anchorDate,
  onClose,
}: {
  documentId: UUID;
  title: string;
  anchorDate?: ISODate | null;
  onClose: () => void;
}) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const setAnchor = useSetRetentionAnchor();
  const [form] = Form.useForm<{ anchorDate?: Dayjs | null }>();

  const submit = async () => {
    // invalid fields are shown on the form itself
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await setAnchor.mutateAsync({ documentId, anchorDate: v.anchorDate ? v.anchorDate.format(ISO_DATE) : null });
      fb.saved();
      onClose();
    } catch {
      // shown in the modal by ProblemAlert
    }
  };

  return (
    <Modal
      open
      title={t('retention.anchorTitle', { title })}
      onOk={() => void submit()}
      confirmLoading={setAnchor.isPending}
      onCancel={onClose}
      destroyOnHidden
    >
      {setAnchor.error ? <ProblemAlert error={setAnchor.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ anchorDate: anchorDate ? dayjs(anchorDate) : null }}>
        <Form.Item name="anchorDate" label={t('retention.field.anchorDate')} extra={t('retention.anchorHint')}>
          <DatePicker format={DATE_FORMAT} aria-label={t('retention.field.anchorDate')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
