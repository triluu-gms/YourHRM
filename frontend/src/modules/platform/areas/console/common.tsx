import { useId, useState, type ReactNode } from 'react';
import { App, Form, Input, Modal, Select, Tag, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem, type UUID } from '@/shared/api';
import { ProblemAlert } from '@/shared/components';
import { PlatformRoles as R } from '../../menu';
import { CONSOLE_NS } from './i18n';
import { stateLabel } from './api';
import { useTenantList } from './queries';

/** Roles that open each part of the console (the backend's `@RequiresPlatformRole` on the endpoints used). */
export const ConsoleRoles = {
  CATALOGUE: [R.COMMERCIAL_ADMIN, R.SUPPORT_AGENT, R.PLATFORM_OPS, R.SECURITY_OFFICER],
  TENANT_VIEW: [R.COMMERCIAL_ADMIN, R.PLATFORM_OPS],
  COMMERCIAL: [R.COMMERCIAL_ADMIN],
  OPS: [R.PLATFORM_OPS],
} as const;

/** Problem codes of the back-office translated by this area (`errors.<code>`), else the shared `<ProblemAlert>`. */
export function ConsoleProblem({ error, style }: { error: unknown; style?: React.CSSProperties }) {
  const { t, i18n } = useTranslation(CONSOLE_NS);
  if (!error) return null;
  if (error instanceof ApiProblem && i18n.exists(`errors.${error.code}`, { ns: CONSOLE_NS })) {
    const english = i18n.language.startsWith('en');
    return (
      <ProblemAlert
        error={new ApiProblem({ ...error.problem, detail: t(`errors.${error.code}`) })}
        style={style}
        {...(english && error.problem.detail ? { description: error.problem.detail } : {})}
      />
    );
  }
  return <ProblemAlert error={error} style={style} />;
}

/** Toasts for mutation outcomes, with this area's problem codes. */
export function useConsoleFeedback() {
  const { message } = App.useApp();
  const { t, i18n } = useTranslation(CONSOLE_NS);
  return {
    done: (text: string) => message.success(text),
    failed: (error: unknown) => {
      if (error instanceof ApiProblem) {
        const own = i18n.exists(`errors.${error.code}`, { ns: CONSOLE_NS });
        message.error(
          own
            ? t(`errors.${error.code}`)
            : t(`error.${error.code}`, { ns: 'common', defaultValue: error.problem.detail ?? t('error.generic', { ns: 'common' }) }),
        );
      } else {
        message.error(error instanceof Error && error.message ? error.message : t('error.generic', { ns: 'common' }));
      }
    },
  };
}

const STATE_COLOURS: Record<string, string> = {
  PROVISIONING: 'blue',
  TRIAL: 'cyan',
  ACTIVE: 'green',
  SUSPENDED_READ_ONLY: 'orange',
  SUSPENDED_LOCKED: 'volcano',
  SUSPENDED: 'orange',
  TERMINATING: 'magenta',
  TERMINATED: 'default',
  PURGED: 'default',
};

export function TenantStateTag({ state, mode }: { state: string; mode?: string | null }) {
  const { t } = useTranslation(CONSOLE_NS);
  const label = stateLabel(state, mode);
  return <Tag color={STATE_COLOURS[label] ?? 'default'}>{t(`state.${label}`, { defaultValue: label })}</Tag>;
}

const STATUS_COLOURS: Record<string, string> = {
  SUCCEEDED: 'green',
  DONE: 'green',
  RUNNING: 'blue',
  FAILED: 'red',
  ROLLED_BACK: 'orange',
  ROLLBACK_FAILED: 'red',
  PENDING: 'gold',
  ACTIVATED: 'green',
  SUPERSEDED: 'default',
  EXPIRED: 'default',
  DRAFT: 'default',
  PUBLISHED: 'green',
  CANCELLED: 'default',
  ACTIVE: 'green',
  ENDED: 'default',
};

/** A status code of this area (`status.<CODE>` in the console namespace, the code otherwise). */
export function ConsoleStatus({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(CONSOLE_NS);
  if (!status) return null;
  return <Tag color={STATUS_COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

/** Decimal from the wire (BigDecimal may arrive as a string) for display. */
export function num(value: number | string | null | undefined): string {
  if (value === null || value === undefined || value === '') return '—';
  const n = typeof value === 'string' ? Number(value) : value;
  return Number.isFinite(n) ? new Intl.NumberFormat('vi-VN').format(n) : String(value);
}

/**
 * Asks for a reason before an audited operator action (state change, job replay/discard, ring, quota): every such
 * call requires one on the backend.
 */
export function ReasonModal({
  open,
  title,
  onCancel,
  onSubmit,
  submitting,
  error,
  okText,
  danger,
  label,
  children,
}: {
  open: boolean;
  title: ReactNode;
  onCancel: () => void;
  onSubmit: (reason: string) => void;
  submitting?: boolean;
  error?: unknown;
  okText?: ReactNode;
  danger?: boolean;
  /** Label of the text field (default "Reason"), e.g. a change ticket. */
  label?: ReactNode;
  children?: ReactNode;
}) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm<{ reason: string }>();
  // a unique form name keeps the field ids unique while a closing modal is still in the DOM
  const formName = `reason-${useId().replace(/[^a-zA-Z0-9]/g, '')}`;
  return (
    <Modal
      open={open}
      title={title}
      onCancel={onCancel}
      okText={okText ?? t('action.confirm')}
      cancelText={t('action.cancel')}
      okButtonProps={{ danger, loading: submitting }}
      onOk={() =>
        void form
          .validateFields()
          .then((v) => onSubmit(v.reason.trim()))
          .catch(() => undefined)
      }
      destroyOnHidden
    >
      {error ? <ConsoleProblem error={error} style={{ marginBottom: 12 }} /> : null}
      {children}
      <Form form={form} name={formName} layout="vertical" preserve={false}>
        <Form.Item name="reason" label={label ?? t('field.reason')} rules={[{ required: true, whitespace: true, message: t('validation.reason') }]}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Small state hook for "which row is the reason modal open for". */
export function useTarget<T>() {
  const [target, setTarget] = useState<T | null>(null);
  return { target, open: (v: T) => setTarget(v), close: () => setTarget(null) };
}

/** Tenant picker over `/platform/tenants` (COMMERCIAL_ADMIN or PLATFORM_OPS). */
export function TenantPicker(props: Omit<SelectProps<UUID>, 'options' | 'loading' | 'showSearch'>) {
  const q = useTenantList({ limit: 500 });
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={q.isLoading}
      options={(q.data ?? []).map((tn) => ({ value: tn.id, label: `${tn.name} (${tn.slug})` }))}
      {...props}
    />
  );
}
