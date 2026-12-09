import { useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { ConfirmButton, DataTable, FormDrawer, PageHeader } from '@/shared/components';
import { DATE_TIME_FORMAT, formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { NOTICE_KINDS, type Notice } from '../api';
import { useCancelNotice, useCreateNotice, useNotices, usePublishNotice } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, ConsoleStatus, useConsoleFeedback } from '../common';

/**
 * Release notes and maintenance notices (US-SAAS-073, PLATFORM_OPS): drafted in vi and en, published at least three
 * working days ahead (or with a short-notice reason), maintenance windows warned about outside 22:00–05:00 or in the
 * payroll days 25–5 and published only once the warnings are acknowledged. Tenants see them in-app, by e-mail and
 * on the banner.
 */
export function NoticesPage() {
  const { t, i18n } = useTranslation(CONSOLE_NS);
  const en = i18n.language.startsWith('en');
  const q = useNotices();
  const cancel = useCancelNotice();
  const feedback = useConsoleFeedback();
  const [creating, setCreating] = useState(false);
  const [publishing, setPublishing] = useState<Notice | null>(null);

  const onCancel = async (n: Notice) => {
    try {
      await cancel.mutateAsync(n.id);
      feedback.done(t('notices.cancelled'));
    } catch (e) {
      feedback.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('notices.title')}
        subTitle={t('notices.subTitle')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('notices.new')}
            </Button>
          </PlatformRoleGate>
        }
      />
      <DataTable<Notice>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('notices.kind'), dataIndex: 'kind', render: (k: string) => <Tag>{t(`noticeKind.${k}`, { defaultValue: k })}</Tag> },
          {
            title: t('notices.titleCol'),
            key: 'title',
            render: (_: unknown, n) => (
              <div>
                {en ? n.titleEn : n.titleVi}
                {n.versionLabel ? <Typography.Text type="secondary"> · {n.versionLabel}</Typography.Text> : null}
              </div>
            ),
          },
          {
            title: t('notices.window'),
            key: 'window',
            render: (_: unknown, n) => (n.endsAt ? `${formatDateTime(n.startsAt)} → ${formatDateTime(n.endsAt)}` : formatDateTime(n.startsAt)),
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsoleStatus status={s} /> },
          {
            title: t('notices.warnings'),
            dataIndex: 'warnings',
            render: (w?: string[] | null) =>
              (w ?? []).map((x) => (
                <Tag key={x} color="orange">
                  {t(`noticeWarning.${x}`, { defaultValue: x })}
                </Tag>
              )),
          },
          { title: t('notices.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => formatDateTime(d) },
          {
            key: 'actions',
            render: (_: unknown, n) =>
              n.status === 'DRAFT' ? (
                <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
                  <Space>
                    <Button size="small" type="primary" onClick={() => setPublishing(n)}>
                      {t('notices.publish')}
                    </Button>
                    <ConfirmButton size="small" danger title={t('notices.cancelConfirm')} onConfirm={() => onCancel(n)}>
                      {t('notices.cancel')}
                    </ConfirmButton>
                  </Space>
                </PlatformRoleGate>
              ) : n.status === 'PUBLISHED' ? (
                <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
                  <ConfirmButton size="small" danger title={t('notices.cancelConfirm')} onConfirm={() => onCancel(n)}>
                    {t('notices.cancel')}
                  </ConfirmButton>
                </PlatformRoleGate>
              ) : null,
          },
        ]}
        expandable={{
          expandedRowRender: (n) => (
            <Typography.Paragraph style={{ whiteSpace: 'pre-wrap', marginBottom: 0 }}>{en ? n.bodyEn : n.bodyVi}</Typography.Paragraph>
          ),
        }}
      />
      {creating ? <NoticeDrawer onClose={() => setCreating(false)} /> : null}
      {publishing ? <PublishModal notice={publishing} onClose={() => setPublishing(null)} /> : null}
    </div>
  );
}

interface DraftValues {
  kind: string;
  versionLabel?: string;
  titleVi: string;
  titleEn: string;
  bodyVi: string;
  bodyEn: string;
  startsAt: Dayjs;
  endsAt?: Dayjs | null;
}

function NoticeDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm<DraftValues>();
  const kind = Form.useWatch('kind', form);
  const create = useCreateNotice();
  const feedback = useConsoleFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await create.mutateAsync({
        kind: v.kind,
        versionLabel: v.versionLabel?.trim() || null,
        titleVi: v.titleVi.trim(),
        titleEn: v.titleEn.trim(),
        bodyVi: v.bodyVi.trim(),
        bodyEn: v.bodyEn.trim(),
        startsAt: v.startsAt.toISOString(),
        endsAt: v.kind === 'MAINTENANCE' && v.endsAt ? v.endsAt.toISOString() : null,
      });
      feedback.done(t('notices.created'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('notices.new')} width={640} onSubmit={() => void submit().catch(() => undefined)} submitting={create.isPending}>
      <ConsoleProblem error={create.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" initialValues={{ kind: 'RELEASE_NOTE' }}>
        <Form.Item name="kind" label={t('notices.kind')}>
          <Select options={NOTICE_KINDS.map((k) => ({ value: k, label: t(`noticeKind.${k}`) }))} />
        </Form.Item>
        <Form.Item name="versionLabel" label={t('notices.versionLabel')}>
          <Input maxLength={40} />
        </Form.Item>
        <Form.Item name="titleVi" label={t('notices.titleVi')} rules={[{ required: true, whitespace: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="titleEn" label={t('notices.titleEn')} rules={[{ required: true, whitespace: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="bodyVi" label={t('notices.bodyVi')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <Form.Item name="bodyEn" label={t('notices.bodyEn')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <Space wrap>
          <Form.Item
            name="startsAt"
            label={kind === 'MAINTENANCE' ? t('notices.windowStart') : t('notices.releaseAt')}
            rules={[{ required: true }]}
          >
            <DatePicker showTime={{ format: 'HH:mm' }} format={DATE_TIME_FORMAT} />
          </Form.Item>
          {kind === 'MAINTENANCE' ? (
            <Form.Item
              name="endsAt"
              label={t('notices.windowEnd')}
              dependencies={['startsAt']}
              rules={[
                { required: true },
                ({ getFieldValue }) => ({
                  validator: (_, v?: Dayjs | null) =>
                    !v || !getFieldValue('startsAt') || v.isAfter(getFieldValue('startsAt'))
                      ? Promise.resolve()
                      : Promise.reject(new Error(t('validation.window'))),
                }),
              ]}
            >
              <DatePicker showTime={{ format: 'HH:mm' }} format={DATE_TIME_FORMAT} />
            </Form.Item>
          ) : null}
        </Space>
        <Typography.Paragraph type="secondary">{t('notices.leadHint')}</Typography.Paragraph>
      </Form>
    </FormDrawer>
  );
}

function PublishModal({ notice, onClose }: { notice: Notice; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const publish = usePublishNotice();
  const feedback = useConsoleFeedback();
  const [reason, setReason] = useState('');
  const [ack, setAck] = useState(false);
  const problemWarnings =
    publish.error instanceof ApiProblem && Array.isArray(publish.error.problem.warnings)
      ? (publish.error.problem.warnings as string[])
      : [];
  const warnings = Array.from(new Set([...(notice.warnings ?? []), ...problemWarnings]));
  const submit = async () => {
    try {
      await publish.mutateAsync({
        id: notice.id,
        body: { shortNoticeReason: reason.trim() || null, acknowledgeWarnings: warnings.length > 0 ? ack : null },
      });
      feedback.done(t('notices.published'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('notices.publishTitle')}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={t('notices.publish')}
      cancelText={t('action.cancel')}
      okButtonProps={{ loading: publish.isPending, disabled: warnings.length > 0 && !ack }}
    >
      <ConsoleProblem error={publish.error} style={{ marginBottom: 12 }} />
      {warnings.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('notices.warningsTitle')}
          description={
            <>
              <ul style={{ margin: 0, paddingLeft: 16 }}>
                {warnings.map((w) => (
                  <li key={w}>{t(`noticeWarning.${w}`, { defaultValue: w })}</li>
                ))}
              </ul>
              <Checkbox checked={ack} onChange={(e) => setAck(e.target.checked)} style={{ marginTop: 8 }}>
                {t('notices.acknowledge')}
              </Checkbox>
            </>
          }
        />
      ) : null}
      <Form layout="vertical">
        <Form.Item label={t('notices.shortNoticeReason')} extra={t('notices.shortNoticeHint')}>
          <Input.TextArea aria-label={t('notices.shortNoticeReason')} rows={2} value={reason} onChange={(e) => setReason(e.target.value)} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
