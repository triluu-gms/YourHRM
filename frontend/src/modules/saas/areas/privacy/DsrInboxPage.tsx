import { useState } from 'react';
import { Button, DatePicker, Form, Input, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { DSR_CHANNELS, DSR_STATUSES, DSR_TYPES, type DsrView } from './api';
import { useDsrList, useOpenDsr, usePurposes } from './queries';
import { CodeLabel, PersonSelect, SubjectName, useBilingual } from './components';
import { PRIVACY_NS } from './i18n';

export const DSR_STATUS_COLOURS: Record<string, string> = {
  RECEIVED: 'blue',
  VERIFYING: 'gold',
  APPROVED: 'cyan',
  IN_PROGRESS: 'processing',
  COMPLETED: 'green',
  REJECTED: 'red',
};

/** Overdue / due-soon flags of an open request (deadline from LPS `PRIVACY.DSR.RESPONSE_DAYS`). */
export function DueFlags({ view }: { view: DsrView }) {
  const { t } = useTranslation(PRIVACY_NS);
  return (
    <Space size={4}>
      <span>{formatDateTime(view.request.dueAt)}</span>
      {view.overdue ? <Tag color="red">{t('dsr.overdue')}</Tag> : null}
      {view.dueSoon ? <Tag color="gold">{t('dsr.dueSoon')}</Tag> : null}
    </Space>
  );
}

/** DSR inbox with the deadline flags and the DPO's intake of requests received by e-mail, on paper or in person (US-SAAS-042). */
export function DsrInboxPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const [status, setStatus] = useState<string | undefined>();
  const [onlyLate, setOnlyLate] = useState(false);
  const [creating, setCreating] = useState(false);
  const q = useDsrList({ status });
  const rows = (q.data ?? []).filter((v) => !onlyLate || v.overdue || v.dueSoon);
  return (
    <div>
      <PageHeader
        title={t('dsr.title')}
        subTitle={t('dsr.subTitle')}
        extra={
          <PermissionGate anyOf={P.DSR_MANAGE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('dsr.new')}
            </Button>
          </PermissionGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={DSR_STATUSES.map((s) => ({ value: s, label: t(`dsrStatus.${s}`) }))}
        />
        <Button type={onlyLate ? 'primary' : 'default'} onClick={() => setOnlyLate(!onlyLate)}>
          {t('dsr.onlyLate')}
        </Button>
      </Space>
      <DataTable<DsrView>
        rowKey={(v) => v.request.id}
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('dsr.receivedAt'), key: 'received', render: (_, v) => formatDateTime(v.request.receivedAt) },
          { title: t('dsr.subject'), key: 'subject', render: (_, v) => <SubjectName subjectType={v.request.subjectType} subjectId={v.request.subjectId} /> },
          { title: t('dsr.type'), key: 'type', render: (_, v) => <CodeLabel group="dsrType" code={v.request.requestType} /> },
          { title: t('dsr.channel'), key: 'channel', render: (_, v) => <CodeLabel group="channel" code={v.request.channel} /> },
          { title: t('field.status'), key: 'status', render: (_, v) => <CodeLabel group="dsrStatus" code={v.request.status} color={DSR_STATUS_COLOURS[v.request.status] ?? 'default'} /> },
          { title: t('dsr.dueAt'), key: 'due', render: (_, v) => <DueFlags view={v} /> },
          {
            key: 'open',
            render: (_, v) => (
              <Link to="/saas/privacy/dsr/$requestId" params={{ requestId: v.request.id }}>
                {t('dsr.open')}
              </Link>
            ),
          },
        ]}
      />
      {creating ? <IntakeDrawer onClose={() => setCreating(false)} /> : null}
    </div>
  );
}

function IntakeDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const feedback = useFeedback();
  const navigate = useNavigate();
  const purposes = usePurposes();
  const open = useOpenDsr();
  const [form] = Form.useForm();
  const type = Form.useWatch('requestType', form) as string | undefined;
  const submit = async () => {
    const v = (await form.validateFields()) as {
      subjectId: string;
      requestType: string;
      channel: string;
      purposeCode?: string;
      description?: string;
      receivedAt: Dayjs;
    };
    const received = v.receivedAt.isSame(dayjs(), 'day') ? dayjs() : v.receivedAt.startOf('day');
    try {
      const created = await open.mutateAsync({
        subjectType: 'PERSON',
        subjectId: v.subjectId,
        requestType: v.requestType,
        channel: v.channel,
        purposeCode: v.requestType === 'WITHDRAW_CONSENT' ? (v.purposeCode ?? null) : null,
        description: v.description || null,
        receivedAt: received.toISOString(),
      });
      feedback.created();
      onClose();
      void navigate({ to: '/saas/privacy/dsr/$requestId', params: { requestId: created.request.id } });
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('dsr.new')} onSubmit={() => void submit()} submitting={open.isPending} error={open.error} submitLabel={t('dsr.register')}>
      <Form form={form} layout="vertical" initialValues={{ channel: 'EMAIL', receivedAt: dayjs() }}>
        <Form.Item name="subjectId" label={t('dsr.subject')} rules={[{ required: true }]}>
          <PersonSelect />
        </Form.Item>
        <Form.Item name="requestType" label={t('dsr.type')} rules={[{ required: true }]}>
          <Select options={DSR_TYPES.map((d) => ({ value: d, label: t(`dsrType.${d}`) }))} />
        </Form.Item>
        {type === 'WITHDRAW_CONSENT' ? (
          <Form.Item name="purposeCode" label={t('consent.purpose')} extra={t('dsr.purposeHint')}>
            <Select allowClear options={(purposes.data ?? []).map((p) => ({ value: p.code, label: name(p.nameVi, p.nameEn) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="channel" label={t('dsr.channel')} rules={[{ required: true }]}>
          <Select options={DSR_CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))} />
        </Form.Item>
        <Form.Item name="receivedAt" label={t('dsr.receivedAt')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} disabledDate={(d) => d.isAfter(dayjs(), 'day')} />
        </Form.Item>
        <Form.Item name="description" label={t('dsr.description')}>
          <Input.TextArea rows={4} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
