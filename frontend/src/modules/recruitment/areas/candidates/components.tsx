import { useState } from 'react';
import { Link } from '@tanstack/react-router';
import { Form, Modal, Select, Space, Tag, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import type { ApplicationView, ReasonKind, StageRef, StageView } from './api';
import { useMessageTemplates, useReasonCodes } from './queries';
import { NS } from './i18n';

export { NS };

const STAGE_COLOURS: Record<string, string> = {
  NEW: 'blue',
  SCREENING: 'cyan',
  ASSESSMENT: 'geekblue',
  INTERVIEW: 'purple',
  OFFER: 'gold',
  PREBOARDING: 'lime',
  HIRED: 'green',
  REJECTED: 'red',
  WITHDRAWN: 'default',
};

/** Stage name in the UI language (falls back to the Vietnamese name). */
export function useStageName() {
  const { i18n } = useTranslation();
  return (s: Pick<StageRef, 'nameVi' | 'nameEn'> | null | undefined) =>
    !s ? '' : i18n.language === 'en' && s.nameEn ? s.nameEn : s.nameVi;
}

export function StageTag({ stage }: { stage: StageRef | StageView | null | undefined }) {
  const name = useStageName();
  if (!stage) return null;
  return <Tag color={STAGE_COLOURS[stage.stageType] ?? 'default'}>{name(stage)}</Tag>;
}

/** Translated code lists: `source.*`, `stageType.*`, `purpose.*`, `appStatus.*`. */
export function useCodeLabel() {
  const { t } = useTranslation(NS);
  return (group: string, code: string | null | undefined) =>
    code ? t(`${group}.${code}`, { defaultValue: code }) : '';
}

export function codeOptions(codes: readonly string[], label: (c: string) => string): SelectProps['options'] {
  return codes.map((c) => ({ value: c, label: label(c) }));
}

/** Reason picker of one kind (BR-REC-029); inactive codes are not offered. */
export function ReasonSelect({ kind, ...rest }: { kind: ReasonKind } & SelectProps<string>) {
  const { i18n } = useTranslation();
  const reasons = useReasonCodes(kind);
  return (
    <Select<string>
      loading={reasons.isLoading}
      options={(reasons.data ?? [])
        .filter((r) => r.active)
        .map((r) => ({ value: r.code, label: i18n.language === 'en' && r.nameEn ? r.nameEn : r.nameVi }))}
      {...rest}
    />
  );
}

export function MessageTemplateSelect(props: SelectProps<string>) {
  const templates = useMessageTemplates();
  return (
    <Select<string>
      loading={templates.isLoading}
      options={(templates.data ?? []).filter((m) => m.active).map((m) => ({ value: m.code, label: m.code }))}
      {...props}
    />
  );
}

/** Asks for a reason code (reject / withdraw), then calls `onConfirm`. */
export function ReasonModal({
  open,
  kind,
  title,
  onCancel,
  onConfirm,
  confirming,
}: {
  open: boolean;
  kind: ReasonKind;
  title: string;
  onCancel: () => void;
  onConfirm: (reasonCode: string) => void;
  confirming?: boolean;
}) {
  const { t } = useTranslation(NS);
  const [reason, setReason] = useState<string>();
  return (
    <Modal
      open={open}
      title={title}
      onCancel={onCancel}
      okButtonProps={{ disabled: !reason, loading: confirming }}
      onOk={() => reason && onConfirm(reason)}
      destroyOnHidden
    >
      <Form layout="vertical">
        <Form.Item label={t('field.reason')} required>
          <ReasonSelect kind={kind} aria-label={t('field.reason')} value={reason} onChange={setReason} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Seconds → "2 d 3 h" style duration. */
export function formatDuration(seconds: number | null | undefined, t: TFunction): string {
  if (seconds === null || seconds === undefined) return '—';
  const days = Math.floor(seconds / 86400);
  const hours = Math.floor((seconds % 86400) / 3600);
  return days > 0 ? t('duration.daysHours', { days, hours }) : t('duration.hours', { hours: Math.max(hours, 0) });
}

const PREBOARDING_STATUSES = ['OFFERED', 'READY_TO_HIRE', 'HIRED'];

/** Links from an application to the interview / offer page and, once offered, to pre-boarding. */
export function ApplicationLinks({ application }: { application: ApplicationView }) {
  const { t } = useTranslation(NS);
  return (
    <Space size="small" wrap>
      <Link to="/recruitment/applications/$applicationId/selection" params={{ applicationId: application.id }}>
        {t('link.selection')}
      </Link>
      {PREBOARDING_STATUSES.includes(application.status) ? (
        <Link to="/recruitment/applications/$applicationId/preboarding" params={{ applicationId: application.id }}>
          {t('link.preboarding')}
        </Link>
      ) : null}
    </Space>
  );
}
