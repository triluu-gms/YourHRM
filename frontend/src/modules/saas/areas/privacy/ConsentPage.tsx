import { useState } from 'react';
import { Button, Card, Checkbox, DatePicker, Form, Input, Select, Space, Tabs, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { CONSENT_CHANNELS, CONSENT_STATUSES, SUBJECT_TYPES, type ConsentRow, type Notice, type Purpose, type SubjectConsent } from './api';
import {
  useConsentAction,
  useConsentHistory,
  useConsentRegister,
  useDefinePurpose,
  useNotices,
  usePublishNotice,
  usePurposes,
  useSaveNotice,
  useSubjectConsents,
} from './queries';
import { CodeLabel, PersonSelect, SubjectName, useBilingual } from './components';
import { PRIVACY_NS } from './i18n';

const CONSENT_COLOURS: Record<string, string> = { GIVEN: 'green', WITHDRAWN: 'red', EXPIRED: 'default' };

/**
 * Consent purposes and versioned notices (US-SAAS-040), the consent register and consents per person (US-SAAS-041).
 * `initialPersonId` (route `?person=`) opens the per-person tab on that person: HR comes here from the People profile
 * to record or withdraw a consent given on paper (BR-PPL-151).
 */
export function ConsentPage({ initialPersonId }: { initialPersonId?: UUID } = {}) {
  const { t } = useTranslation(PRIVACY_NS);
  return (
    <div>
      <PageHeader title={t('consent.title')} subTitle={t('consent.subTitle')} />
      <Tabs
        destroyOnHidden
        defaultActiveKey={initialPersonId ? 'person' : 'purposes'}
        items={[
          { key: 'purposes', label: t('consent.tabPurposes'), children: <PurposesTab /> },
          { key: 'register', label: t('consent.tabRegister'), children: <RegisterTab /> },
          { key: 'person', label: t('consent.tabPerson'), children: <PersonTab initialPersonId={initialPersonId} /> },
        ]}
      />
    </div>
  );
}

export function ConsentStatus({ status }: { status: string }) {
  const { t } = useTranslation(PRIVACY_NS);
  return <Tag color={CONSENT_COLOURS[status] ?? 'default'}>{t(`consentStatus.${status}`, { defaultValue: status })}</Tag>;
}

// ------------------------------------------------------------------------------------------------ purposes

function PurposesTab() {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const q = usePurposes();
  const [selected, setSelected] = useState<Purpose | null>(null);
  const [creating, setCreating] = useState(false);
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <PermissionGate anyOf={P.CONSENT_NOTICE_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
            {t('consent.newPurpose')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<Purpose>
        rowKey="code"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowClassName={(p) => (p.code === selected?.code ? 'ant-table-row-selected' : '')}
        columns={[
          { title: t('consent.purpose'), dataIndex: 'code', render: (c: string, p) => <span title={c}>{name(p.nameVi, p.nameEn)}</span> },
          { title: t('field.module'), dataIndex: 'module', render: (m: string) => <CodeLabel group="module" code={m} /> },
          { title: t('consent.subjectType'), dataIndex: 'subjectType', render: (s: string) => <CodeLabel group="subjectType" code={s} /> },
          {
            title: t('consent.currentNotice'),
            dataIndex: 'currentNoticeVersion',
            render: (v?: number | null) => (v ? t('consent.versionNo', { version: v }) : <Tag color="orange">{t('consent.noNotice')}</Tag>),
          },
          { title: t('field.active'), dataIndex: 'active', render: (a: boolean) => (a ? t('common.yes') : t('common.no')) },
          {
            key: 'notices',
            render: (_, p) => (
              <Button size="small" onClick={() => setSelected(p)}>
                {t('consent.notices')}
              </Button>
            ),
          },
        ]}
      />
      {selected ? <NoticesCard purpose={selected} /> : null}
      <PurposeDrawer open={creating} onClose={() => setCreating(false)} />
    </>
  );
}

function PurposeDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const define = useDefinePurpose();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await define.mutateAsync({ ...v, code: `tenant.${v.code}`, active: true });
      feedback.created();
      define.reset();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('consent.newPurpose')} onSubmit={() => void submit()} submitting={define.isPending} error={define.error}>
      <Form form={form} layout="vertical" initialValues={{ subjectType: 'PERSON' }}>
        <Form.Item
          name="code"
          label={t('consent.code')}
          extra={t('consent.codeHint')}
          rules={[{ required: true }, { pattern: /^[a-z0-9_]+$/, message: t('consent.codePattern') }]}
        >
          <Input addonBefore="tenant." />
        </Form.Item>
        <Form.Item name="subjectType" label={t('consent.subjectType')} rules={[{ required: true }]}>
          <Select options={SUBJECT_TYPES.map((s) => ({ value: s, label: t(`subjectType.${s}`) }))} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('field.nameEn')}>
          <Input />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function NoticesCard({ purpose }: { purpose: Purpose }) {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const feedback = useFeedback();
  const q = useNotices(purpose.code);
  const publish = usePublishNotice(purpose.code);
  const [editing, setEditing] = useState<Notice | 'new' | null>(null);
  const [viewing, setViewing] = useState<Notice | null>(null);
  const doPublish = async (n: Notice) => {
    try {
      await publish.mutateAsync({ id: n.id, version: n.version });
      feedback.done(t('consent.published'));
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <Card
      size="small"
      style={{ marginTop: 16 }}
      title={t('consent.noticesOf', { purpose: name(purpose.nameVi, purpose.nameEn) })}
      extra={
        <PermissionGate anyOf={P.CONSENT_NOTICE_UPDATE}>
          <Button icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {t('consent.newNotice')}
          </Button>
        </PermissionGate>
      }
    >
      <DataTable<Notice>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('consent.version'), dataIndex: 'versionNo', render: (v: number) => t('consent.versionNo', { version: v }) },
          { title: t('consent.noticeTitle'), key: 'title', render: (_, n) => name(n.titleVi, n.titleEn) },
          { title: t('consent.validFrom'), dataIndex: 'validFrom', render: formatDate },
          { title: t('consent.requiresReconsent'), dataIndex: 'requiresReconsent', render: (r: boolean) => (r ? <Tag color="purple">{t('consent.reconsent')}</Tag> : '—') },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
          { title: t('consent.publishedAt'), dataIndex: 'publishedAt', render: formatDateTime },
          {
            key: 'actions',
            render: (_, n) => (
              <Space>
                <Button size="small" onClick={() => setViewing(n)}>
                  {t('consent.read')}
                </Button>
                {n.status === 'DRAFT' ? (
                  <PermissionGate anyOf={P.CONSENT_NOTICE_UPDATE}>
                    <Button size="small" onClick={() => setEditing(n)}>
                      {t('consent.edit')}
                    </Button>
                    <ConfirmButton size="small" type="primary" title={t('consent.publishConfirm')} loading={publish.isPending} onConfirm={() => doPublish(n)}>
                      {t('consent.publish')}
                    </ConfirmButton>
                  </PermissionGate>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {editing ? <NoticeDrawer purpose={purpose.code} notice={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
      <FormDrawer
        open={!!viewing}
        onClose={() => setViewing(null)}
        title={viewing ? `${t('consent.versionNo', { version: viewing.versionNo })} · ${name(viewing.titleVi, viewing.titleEn)}` : ''}
        onSubmit={() => setViewing(null)}
        submitLabel={t('consent.close')}
        width={680}
      >
        {viewing ? (
          <Tabs
            items={[
              {
                key: 'vi',
                label: 'Tiếng Việt',
                children: (
                  <>
                    <Typography.Title level={5}>{viewing.titleVi}</Typography.Title>
                    <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{viewing.bodyVi}</Typography.Paragraph>
                  </>
                ),
              },
              {
                key: 'en',
                label: 'English',
                children: (
                  <>
                    <Typography.Title level={5}>{viewing.titleEn ?? '—'}</Typography.Title>
                    <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{viewing.bodyEn ?? '—'}</Typography.Paragraph>
                  </>
                ),
              },
            ]}
          />
        ) : null}
      </FormDrawer>
    </Card>
  );
}

function NoticeDrawer({ purpose, notice, onClose }: { purpose: string; notice: Notice | null; onClose: () => void }) {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const save = useSaveNotice(purpose);
  const submit = async () => {
    const v = (await form.validateFields()) as {
      titleVi: string;
      titleEn?: string;
      bodyVi: string;
      bodyEn?: string;
      validFrom: Dayjs;
      requiresReconsent?: boolean;
    };
    try {
      await save.mutateAsync({
        id: notice?.id,
        body: {
          titleVi: v.titleVi,
          titleEn: v.titleEn || null,
          bodyVi: v.bodyVi,
          bodyEn: v.bodyEn || null,
          validFrom: v.validFrom.format(ISO_DATE),
          requiresReconsent: !!v.requiresReconsent,
          version: notice?.version ?? null,
        },
      });
      feedback.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      width={720}
      title={notice ? t('consent.editNotice', { version: notice.versionNo }) : t('consent.newNotice')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={
          notice
            ? { ...notice, validFrom: dayjs(notice.validFrom) }
            : { validFrom: dayjs().add(1, 'day'), requiresReconsent: false }
        }
      >
        <Form.Item name="titleVi" label={t('consent.titleVi')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="bodyVi" label={t('consent.bodyVi')} rules={[{ required: true }]}>
          <Input.TextArea rows={6} />
        </Form.Item>
        <Form.Item name="titleEn" label={t('consent.titleEn')}>
          <Input />
        </Form.Item>
        <Form.Item name="bodyEn" label={t('consent.bodyEn')}>
          <Input.TextArea rows={6} />
        </Form.Item>
        <Form.Item name="validFrom" label={t('consent.validFrom')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} />
        </Form.Item>
        <Form.Item name="requiresReconsent" valuePropName="checked" extra={t('consent.reconsentHint')}>
          <Checkbox>{t('consent.requiresReconsent')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ register

function RegisterTab() {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const purposes = usePurposes();
  const [purpose, setPurpose] = useState<string | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const q = useConsentRegister({ purpose, status, limit: 500 });
  const purposeName = (code: string) => {
    const p = purposes.data?.find((x) => x.code === code);
    return p ? name(p.nameVi, p.nameEn) : code;
  };
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('consent.purpose')}
          placeholder={t('consent.purpose')}
          style={{ width: 280 }}
          value={purpose}
          onChange={setPurpose}
          options={(purposes.data ?? []).map((p) => ({ value: p.code, label: name(p.nameVi, p.nameEn) }))}
        />
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={CONSENT_STATUSES.map((s) => ({ value: s, label: t(`consentStatus.${s}`) }))}
        />
      </Space>
      <DataTable<ConsentRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('consent.subject'), key: 'subject', render: (_, c) => <SubjectName subjectType={c.subjectType} subjectId={c.subjectId} /> },
          { title: t('consent.purpose'), dataIndex: 'purposeCode', render: (c: string) => <span title={c}>{purposeName(c)}</span> },
          { title: t('consent.version'), dataIndex: 'noticeVersion', render: (v?: string | null) => (v ? t('consent.versionNo', { version: v }) : '—') },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsentStatus status={s} /> },
          { title: t('consent.channel'), dataIndex: 'channel', render: (c?: string | null) => <CodeLabel group="channel" code={c} /> },
          { title: t('consent.givenAt'), dataIndex: 'givenAt', render: formatDateTime },
          { title: t('consent.withdrawnAt'), dataIndex: 'withdrawnAt', render: formatDateTime },
        ]}
      />
    </>
  );
}

// ------------------------------------------------------------------------------------------------ per person

function PersonTab({ initialPersonId }: { initialPersonId?: UUID }) {
  const { t } = useTranslation(PRIVACY_NS);
  const name = useBilingual();
  const feedback = useFeedback();
  const [personId, setPersonId] = useState<UUID | undefined>(initialPersonId);
  const [channel, setChannel] = useState<string>('PAPER');
  const consents = useSubjectConsents('PERSON', personId);
  const history = useConsentHistory('PERSON', personId);
  const action = useConsentAction();
  const act = async (c: SubjectConsent, withdraw: boolean) => {
    if (!personId) return;
    try {
      await action.mutateAsync({
        withdraw,
        body: { subjectType: 'PERSON', subjectId: personId, purposeCode: c.purposeCode, noticeVersion: withdraw ? null : (c.notice?.versionNo ?? null), channel },
      });
      feedback.done(withdraw ? t('consent.withdrawn') : t('consent.recorded'));
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <PersonSelect aria-label={t('consent.subject')} style={{ width: 340 }} value={personId} onChange={setPersonId} />
        <PermissionGate anyOf={P.DSR_MANAGE}>
          <Space>
            <Typography.Text>{t('consent.channel')}</Typography.Text>
            <Select
              aria-label={t('consent.channel')}
              style={{ width: 200 }}
              value={channel}
              onChange={setChannel}
              options={CONSENT_CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))}
            />
          </Space>
        </PermissionGate>
      </Space>
      {!personId ? (
        <Typography.Paragraph type="secondary">{t('consent.pickPerson')}</Typography.Paragraph>
      ) : (
        <>
          <DataTable<SubjectConsent>
            rowKey="purposeCode"
            data={consents.data}
            isLoading={consents.isLoading}
            error={consents.error}
            columns={[
              { title: t('consent.purpose'), dataIndex: 'purposeCode', render: (c: string, s) => <span title={c}>{name(s.nameVi, s.nameEn)}</span> },
              {
                title: t('consent.noticeInEffect'),
                key: 'notice',
                render: (_, s) => (s.notice ? t('consent.versionNo', { version: s.notice.versionNo }) : <Tag color="orange">{t('consent.noNotice')}</Tag>),
              },
              {
                title: t('consent.consented'),
                key: 'consented',
                render: (_, s) =>
                  s.consented ? (
                    <Tag color="green">{t('consent.yes')}</Tag>
                  ) : s.reconsentRequired ? (
                    <Tag color="purple">{t('consent.reconsentRequired')}</Tag>
                  ) : (
                    <Tag>{t('consent.no')}</Tag>
                  ),
              },
              { title: t('consent.givenAt'), key: 'given', render: (_, s) => formatDateTime(s.current?.givenAt) || '—' },
              { title: t('consent.channel'), key: 'channel', render: (_, s) => <CodeLabel group="channel" code={s.current?.channel} /> },
              {
                key: 'actions',
                render: (_, s) => (
                  <PermissionGate anyOf={P.DSR_MANAGE}>
                    {s.consented ? (
                      <ConfirmButton size="small" danger title={t('consent.withdrawConfirm')} onConfirm={() => act(s, true)}>
                        {t('consent.withdraw')}
                      </ConfirmButton>
                    ) : (
                      <ConfirmButton size="small" disabled={!s.notice} title={t('consent.recordConfirm', { version: s.notice?.versionNo })} onConfirm={() => act(s, false)}>
                        {t('consent.record')}
                      </ConfirmButton>
                    )}
                  </PermissionGate>
                ),
              },
            ]}
          />
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {t('consent.history')}
          </Typography.Title>
          <DataTable<ConsentRow>
            data={history.data}
            isLoading={history.isLoading}
            error={history.error}
            columns={[
              {
                title: t('consent.purpose'),
                dataIndex: 'purposeCode',
                render: (c: string) => {
                  const s = consents.data?.find((x) => x.purposeCode === c);
                  return <span title={c}>{s ? name(s.nameVi, s.nameEn) : c}</span>;
                },
              },
              { title: t('consent.version'), dataIndex: 'noticeVersion', render: (v?: string | null) => (v ? t('consent.versionNo', { version: v }) : '—') },
              { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsentStatus status={s} /> },
              { title: t('consent.channel'), dataIndex: 'channel', render: (c?: string | null) => <CodeLabel group="channel" code={c} /> },
              { title: t('consent.givenAt'), dataIndex: 'givenAt', render: formatDateTime },
              { title: t('consent.withdrawnAt'), dataIndex: 'withdrawnAt', render: formatDateTime },
              { title: t('consent.withdrawnChannel'), dataIndex: 'withdrawnChannel', render: (c?: string | null) => <CodeLabel group="channel" code={c} /> },
            ]}
          />
        </>
      )}
    </>
  );
}
