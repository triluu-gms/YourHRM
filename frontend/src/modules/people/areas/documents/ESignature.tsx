import { useEffect, useState } from 'react';
import { Alert, Button, Card, Form, Input, Space, Tag, Typography } from 'antd';
import { SignatureOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PeoplePermissions as P } from '../../permissions';
import { OPEN_ENVELOPE_STATUSES, type ESIGN_SEGMENTS, type EnvelopeView, type SendForSignature } from './api';
import { useEnvelopeAction, useEnvelopes, useESignCapabilities, useSendForSignature } from './queries';
import './i18n';

const ENVELOPE_COLOURS: Record<string, string> = {
  SENT: 'blue',
  EMPLOYEE_SIGNED: 'cyan',
  EMPLOYER_SIGNED: 'cyan',
  COMPLETED: 'green',
  DECLINED: 'red',
  EXPIRED: 'orange',
  FAILED: 'red',
};

export function EnvelopeStatus({ status }: { status: string }) {
  const { t } = useTranslation('people-documents');
  return <Tag color={ENVELOPE_COLOURS[status] ?? 'default'}>{t(`esign.statuses.${status}`, { defaultValue: status })}</Tag>;
}

/** E-signature requests of a person (BR-PPL-058/134): status, signers, national platform; refresh / cancel. */
export function EnvelopesCard({ personId }: { personId: UUID }) {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const query = useEnvelopes(personId);
  const action = useEnvelopeAction();

  const run = async (id: UUID, a: 'refresh' | 'cancel' | 'national') => {
    try {
      await action.mutateAsync({ id, action: a });
      fb.done();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Card size="small" title={t('esign.title')}>
      <DataTable<EnvelopeView>
        size="small"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('esign.subject'), dataIndex: 'subjectType', render: (s: string) => t(`esign.subjectTypes.${s}`, { defaultValue: s }) },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (s: string, e) => (
              <Space direction="vertical" size={0}>
                <EnvelopeStatus status={s} />
                {e.declineReason ? <Typography.Text type="danger">{t('esign.declined', { reason: e.declineReason })}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: t('esign.signers'),
            dataIndex: 'signers',
            render: (signers: EnvelopeView['signers']) => (
              <Space direction="vertical" size={0}>
                {signers.map((s, i) => (
                  <span key={i}>
                    {t(`esign.roles.${s.role}`, { defaultValue: s.role })}: {s.name ?? '—'}{' '}
                    {s.status ? <StatusTag status={s.status} /> : null}
                  </span>
                ))}
              </Space>
            ),
          },
          { title: t('esign.expiresOn'), dataIndex: 'expiresOn', render: (v: string | null) => formatDate(v) },
          {
            title: t('esign.national'),
            dataIndex: 'nationalPlatformStatus',
            render: (s: string, e) => (
              <span title={e.nationalPlatformError ?? e.nationalPlatformRef ?? undefined}>
                {t(`esign.nationalStatuses.${s}`, { defaultValue: s })}
              </span>
            ),
          },
          { title: t('esign.sentAt'), dataIndex: 'sentAt', render: (v: string | null) => formatDateTime(v) },
          {
            key: 'actions',
            render: (_, e) => (
              <Space size={0} wrap>
                {OPEN_ENVELOPE_STATUSES.includes(e.status) ? (
                  <>
                    <Button type="link" size="small" onClick={() => void run(e.id, 'refresh')}>
                      {t('esign.refresh')}
                    </Button>
                    <ConfirmButton type="link" size="small" danger title={t('esign.cancelConfirm')} onConfirm={() => run(e.id, 'cancel')}>
                      {t('esign.cancel')}
                    </ConfirmButton>
                  </>
                ) : null}
                {e.status === 'COMPLETED' && (e.nationalPlatformStatus === 'FAILED' || e.nationalPlatformStatus === 'PENDING') ? (
                  <Button type="link" size="small" onClick={() => void run(e.id, 'national')}>
                    {t('esign.registerNational')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
    </Card>
  );
}

/**
 * "Send for e-signature" button of a contract, appendix, decision or letter (BR-PPL-058/134). Hidden without
 * `hr.esign.send`; disabled with a hint when no signing provider is connected.
 */
export function SendForSignatureButton({
  subjectType,
  subjectId,
  disabled,
}: {
  subjectType: keyof typeof ESIGN_SEGMENTS;
  subjectId: UUID;
  disabled?: boolean;
}) {
  const { t } = useTranslation('people-documents');
  const allowed = usePermission(P.ESIGN_SEND);
  const caps = useESignCapabilities(allowed);
  const [open, setOpen] = useState(false);
  if (!allowed) return null;
  const available = caps.data?.available ?? false;
  return (
    <>
      <Button
        icon={<SignatureOutlined />}
        disabled={disabled || !available}
        title={!available ? t('esign.unavailable') : undefined}
        onClick={() => setOpen(true)}
      >
        {t('esign.send')}
      </Button>
      <SendDrawer subjectType={subjectType} subjectId={subjectId} open={open} onClose={() => setOpen(false)} />
    </>
  );
}

function SendDrawer({
  subjectType,
  subjectId,
  open,
  onClose,
}: {
  subjectType: keyof typeof ESIGN_SEGMENTS;
  subjectId: UUID;
  open: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const [form] = Form.useForm<SendForSignature>();
  const send = useSendForSignature();
  const employeeSigns = subjectType === 'CONTRACT' || subjectType === 'APPENDIX';

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    send.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: SendForSignature;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body: SendForSignature = {
      employerSignerName: v.employerSignerName?.trim() || null,
      employerSignerEmail: v.employerSignerEmail?.trim() || null,
      employeeEmail: v.employeeEmail?.trim() || null,
      message: v.message?.trim() || null,
    };
    try {
      await send.mutateAsync({ subjectType, id: subjectId, body });
      fb.done(t('esign.sent'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={`${t('esign.send')} – ${t(`esign.subjectTypes.${subjectType}`)}`}
      onSubmit={() => void submit()}
      submitting={send.isPending}
      error={send.error}
      submitLabel={t('esign.send')}
      width={480}
    >
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t(employeeSigns ? 'esign.orderBoth' : 'esign.orderEmployer')} />
      <Form form={form} layout="vertical">
        <Form.Item name="employerSignerName" label={t('esign.employerSignerName')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="employerSignerEmail" label={t('esign.employerSignerEmail')} rules={[{ type: 'email' }, { max: 254 }]}>
          <Input />
        </Form.Item>
        {employeeSigns ? (
          <Form.Item name="employeeEmail" label={t('esign.employeeEmail')} rules={[{ type: 'email' }, { max: 254 }]}>
            <Input />
          </Form.Item>
        ) : null}
        <Form.Item name="message" label={t('esign.message')} rules={[{ max: 1000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
