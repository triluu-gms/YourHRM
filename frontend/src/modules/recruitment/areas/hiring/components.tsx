import { useState, type ReactNode } from 'react';
import { Button, Input, Modal, Tag, type ButtonProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { HIRING_NS } from './i18n';

export const NS = HIRING_NS;

/** A button that asks for a mandatory reason in a dialog, then calls `onConfirm(reason)`. */
export function ReasonButton({
  label,
  title,
  onConfirm,
  loading,
  ...rest
}: {
  label: ReactNode;
  title?: ReactNode;
  onConfirm: (reason: string) => Promise<unknown> | void;
  loading?: boolean;
} & Omit<ButtonProps, 'onClick' | 'children' | 'title'>) {
  const { t } = useTranslation(NS);
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  return (
    <>
      <Button {...rest} onClick={() => setOpen(true)}>
        {label}
      </Button>
      <Modal
        open={open}
        title={title ?? label}
        okText={label}
        okButtonProps={{ disabled: reason.trim().length === 0, loading }}
        onCancel={() => setOpen(false)}
        onOk={async () => {
          await onConfirm(reason.trim());
          setOpen(false);
          setReason('');
        }}
        destroyOnHidden
      >
        <Input.TextArea
          aria-label={t('common.reason')}
          placeholder={t('common.reason')}
          value={reason}
          onChange={(e) => setReason(e.target.value)}
          rows={3}
        />
      </Modal>
    </>
  );
}

const COLOURS: Record<string, string> = {
  PENDING: 'default',
  SUBMITTED: 'blue',
  VERIFIED: 'green',
  REJECTED: 'red',
  WAIVED: 'purple',
  ACCEPTED: 'green',
  FAILED: 'red',
  CANCELLED: 'orange',
  WITHDRAWN: 'default',
  IN_PROCESS: 'blue',
  HIRED: 'green',
  BONUS_PENDING: 'gold',
  BONUS_PAID: 'green',
  CLOSED: 'default',
  CONSENT_PENDING: 'gold',
  QUALIFIED: 'gold',
  BONUS_INSTRUCTED: 'gold',
  NOT_QUALIFIED: 'default',
  ACTIVE: 'green',
  VOIDED: 'default',
};

/** A status tag with the area's labels (`<group>.<status>`). */
export function CodeTag({ group, code }: { group: string; code: string | null | undefined }) {
  const { t } = useTranslation(NS);
  if (!code) return null;
  return <Tag color={COLOURS[code] ?? 'default'}>{t(`${group}.${code}`, { defaultValue: code })}</Tag>;
}
