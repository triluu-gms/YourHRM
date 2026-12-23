import { Form, Input, Modal, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { localizedName } from '@/shared/format';
import { useOrgUnits } from '../../common';
import type { DayStatus, TripStatus } from './api';
import { MSS_NS } from './i18n';

export const NS = MSS_NS;

const STATUS_COLOUR: Record<DayStatus, string> = {
  PRESENT: 'green',
  LATE: 'orange',
  ABSENT: 'red',
  NOT_YET: 'default',
  ON_LEAVE: 'blue',
  ON_TRIP: 'geekblue',
  WFH: 'cyan',
  OFF: 'default',
};

export function DayStatusTag({ status }: { status: DayStatus }) {
  const { t } = useTranslation(NS);
  return <Tag color={STATUS_COLOUR[status]}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

const TRIP_COLOUR: Record<TripStatus, string> = {
  DRAFT: 'default',
  PENDING: 'gold',
  APPROVED: 'green',
  REJECTED: 'red',
  CANCELLED: 'default',
};

export function TripStatusTag({ status }: { status: TripStatus }) {
  const { t } = useTranslation(NS);
  return <Tag color={TRIP_COLOUR[status]}>{t(`tripStatus.${status}`, { defaultValue: status })}</Tag>;
}

/** Org unit id → "code – name" from Core's lookup; never shows the id. */
export function OrgUnitName({ id }: { id: UUID | null | undefined }) {
  const { i18n } = useTranslation();
  const q = useOrgUnits();
  const ou = (q.data ?? []).find((x) => x.id === id);
  if (!id) return null;
  return <Typography.Text>{ou ? `${ou.code} – ${localizedName(ou, i18n.language)}` : '—'}</Typography.Text>;
}

/** Minutes as "h:mm". */
export function hm(minutes: number | null | undefined): string {
  if (minutes == null) return '—';
  const h = Math.floor(minutes / 60);
  const m = Math.abs(minutes % 60);
  return `${h}:${String(m).padStart(2, '0')}`;
}

/** A modal asking for a required text (reason / comment) before an action. */
export function ReasonModal({
  open,
  title,
  label,
  loading,
  onOk,
  onCancel,
}: {
  open: boolean;
  title: string;
  label: string;
  loading?: boolean;
  onOk: (text: string) => void;
  onCancel: () => void;
}) {
  const [form] = Form.useForm<{ text: string }>();
  return (
    <Modal
      open={open}
      title={title}
      confirmLoading={loading}
      destroyOnHidden
      onCancel={onCancel}
      onOk={() => void form.validateFields().then((v) => onOk(v.text.trim()))}
    >
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item name="text" label={label} rules={[{ required: true, whitespace: true }, { max: 1000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
