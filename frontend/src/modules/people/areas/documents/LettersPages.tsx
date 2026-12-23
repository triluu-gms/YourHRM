import { useEffect, useState } from 'react';
import { Button, Form, Input, InputNumber, Select, Space, Typography } from 'antd';
import { DownloadOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { EmployeeSelect } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import type { EmploymentRef } from '../ess/api';
import { useMyProfile } from '../ess/queries';
import { LETTER_STATUSES, LETTER_TYPES, documentsApi, type LetterRequest, type LetterType, type LetterView } from './api';
import { SendForSignatureButton } from './ESignature';
import { useCancelMyLetter, useIssueLetter, useLetters, useMyLetters, useOpenLink, useRequestLetter, useRetryLetter } from './queries';
import './i18n';

function useLetterLabels() {
  const { t } = useTranslation('people-documents');
  return {
    type: (v: string) => t(`letters.types.${v}`, { defaultValue: v }),
    statuses: t('letters.statuses', { returnObjects: true }) as Record<string, string>,
  };
}

/** HR list of letters (BR-PPL-132): filter by status, issue directly, retry failed generation, download, e-sign. */
export function LettersPage() {
  const { t } = useTranslation('people-documents');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const labels = useLetterLabels();
  const [status, setStatus] = useState<string | undefined>();
  const [issuing, setIssuing] = useState(false);
  const query = useLetters(status);
  const canIssue = usePermission(P.LETTER_ISSUE);
  const retry = useRetryLetter();
  const open = useOpenLink();

  const run = async (fn: () => Promise<unknown>, done?: string) => {
    try {
      await fn();
      if (done) fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('letters.title')} subTitle={t('letters.intro')}>
        <Space>
          <Select
            aria-label={t('common.status')}
            allowClear
            style={{ width: 200 }}
            placeholder={t('letters.allStatuses')}
            value={status}
            onChange={setStatus}
            options={LETTER_STATUSES.map((s) => ({ value: s, label: labels.statuses[s] }))}
          />
          {canIssue ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setIssuing(true)}>
              {t('letters.issue')}
            </Button>
          ) : null}
        </Space>
      </PageHeader>
      <DataTable<LetterView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('letters.empty') }}
        columns={[
          { title: t('common.person'), key: 'person', render: (_, l) => `${l.employeeNo ?? ''} – ${l.fullName ?? ''}` },
          { title: t('letters.type'), dataIndex: 'letterType', render: labels.type },
          { title: t('letters.language'), dataIndex: 'language', render: (v: string) => t(`letters.languages.${v}`) },
          { title: t('letters.channel'), dataIndex: 'channel', render: (v: string) => t(`letters.channels.${v}`, { defaultValue: v }) },
          { title: t('letters.requestedAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (s: string, l) => (
              <Space direction="vertical" size={0}>
                <StatusTag status={s} labels={labels.statuses} />
                {l.failureReason ? <Typography.Text type="danger">{tc(`error.${l.failureReason}`, { defaultValue: l.failureReason })}</Typography.Text> : null}
                {l.decisionNote ? <Typography.Text type="secondary">{l.decisionNote}</Typography.Text> : null}
              </Space>
            ),
          },
          { title: t('letters.number'), dataIndex: 'documentNumber', render: (v: string | null) => v ?? '—' },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_, l) => (
              <Space size={0} wrap>
                {l.status === 'ISSUED' ? (
                  <Button
                    type="link"
                    size="small"
                    icon={<DownloadOutlined />}
                    onClick={() => void run(() => open.mutateAsync(() => documentsApi.letterLink(l.id)))}
                  >
                    {t('common.download')}
                  </Button>
                ) : null}
                {canIssue && l.status === 'FAILED' ? (
                  <Button type="link" size="small" onClick={() => void run(() => retry.mutateAsync(l.id), t('letters.retried'))}>
                    {t('letters.retry')}
                  </Button>
                ) : null}
                {l.status === 'ISSUED' ? <SendForSignatureButton subjectType="LETTER" subjectId={l.id} /> : null}
              </Space>
            ),
          },
        ]}
      />
      <LetterDrawer mode="hr" open={issuing} onClose={() => setIssuing(false)} />
    </div>
  );
}

/** ESS "My HR letters" (BR-PPL-132): request, follow, withdraw while pending, download when issued. */
export function MyLettersPage() {
  const { t } = useTranslation('people-documents');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const labels = useLetterLabels();
  const query = useMyLetters();
  const canRequest = usePermission(P.ESS_REQUEST);
  const cancel = useCancelMyLetter();
  const open = useOpenLink();
  const profile = useMyProfile();
  const [requesting, setRequesting] = useState(false);

  const run = async (fn: () => Promise<unknown>, done?: string) => {
    try {
      await fn();
      if (done) fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('letters.myTitle')} subTitle={t('letters.myIntro')}>
        {canRequest ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setRequesting(true)}>
            {t('letters.request')}
          </Button>
        ) : null}
      </PageHeader>
      <DataTable<LetterView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('letters.empty') }}
        columns={[
          { title: t('letters.type'), dataIndex: 'letterType', render: labels.type },
          { title: t('letters.language'), dataIndex: 'language', render: (v: string) => t(`letters.languages.${v}`) },
          { title: t('letters.purpose'), dataIndex: 'purpose', render: (v: string | null) => v ?? '—' },
          { title: t('letters.requestedAt'), dataIndex: 'createdAt', render: (v: string) => formatDate(v) },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (s: string, l) => (
              <Space direction="vertical" size={0}>
                <StatusTag status={s} labels={labels.statuses} />
                {l.decisionNote ? <Typography.Text type="secondary">{l.decisionNote}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_, l) => (
              <Space size={0}>
                {l.status === 'ISSUED' ? (
                  <Button
                    type="link"
                    size="small"
                    icon={<DownloadOutlined />}
                    onClick={() => void run(() => open.mutateAsync(() => documentsApi.myLetterLink(l.id)))}
                  >
                    {t('common.download')}
                  </Button>
                ) : null}
                {l.status === 'PENDING_APPROVAL' ? (
                  <ConfirmButton type="link" size="small" danger title={t('letters.cancelConfirm')} onConfirm={() => run(() => cancel.mutateAsync(l.id), t('letters.cancelled'))}>
                    {t('letters.cancel')}
                  </ConfirmButton>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      <LetterDrawer mode="ess" open={requesting} onClose={() => setRequesting(false)} myEmployments={profile.data?.employments ?? []} />
    </div>
  );
}

interface LetterValues {
  employmentId?: UUID;
  letterType: LetterType;
  language: 'VI' | 'EN';
  purpose?: string;
  addressee?: string;
  incomeMonths?: number | null;
}

function LetterDrawer({
  mode,
  open,
  onClose,
  myEmployments = [],
}: {
  mode: 'hr' | 'ess';
  open: boolean;
  onClose: () => void;
  myEmployments?: EmploymentRef[];
}) {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const labels = useLetterLabels();
  const [form] = Form.useForm<LetterValues>();
  const request = useRequestLetter();
  const issue = useIssueLetter();
  const mutation = mode === 'hr' ? issue : request;
  const letterType = Form.useWatch('letterType', form);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    form.setFieldsValue({ language: 'VI', incomeMonths: 6 });
    mutation.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: LetterValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body: LetterRequest = {
      employmentId: v.employmentId ?? null,
      letterType: v.letterType,
      language: v.language,
      purpose: v.purpose?.trim() || null,
      addressee: v.addressee?.trim() || null,
      incomeMonths: v.letterType === 'INCOME_CONFIRMATION' ? (v.incomeMonths ?? null) : null,
    };
    try {
      await mutation.mutateAsync(body);
      fb.done(mode === 'hr' ? t('letters.issued') : t('letters.requested'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={mode === 'hr' ? t('letters.issue') : t('letters.request')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
      width={480}
    >
      <Form form={form} layout="vertical">
        {mode === 'hr' ? (
          <Form.Item name="employmentId" label={t('letters.employment')} rules={[{ required: true, message: t('letters.employmentRequired') }]}>
            <EmployeeSelect />
          </Form.Item>
        ) : myEmployments.length > 1 ? (
          <Form.Item name="employmentId" label={t('letters.employment')}>
            <Select allowClear options={myEmployments.map((e) => ({ value: e.employmentId, label: e.employeeNo }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="letterType" label={t('letters.type')} rules={[{ required: true, message: t('letters.typeRequired') }]}>
          <Select options={LETTER_TYPES.map((v) => ({ value: v, label: labels.type(v) }))} />
        </Form.Item>
        <Form.Item name="language" label={t('letters.language')} rules={[{ required: true }]}>
          <Select options={(['VI', 'EN'] as const).map((v) => ({ value: v, label: t(`letters.languages.${v}`) }))} />
        </Form.Item>
        {letterType === 'INCOME_CONFIRMATION' ? (
          <Form.Item name="incomeMonths" label={t('letters.incomeMonths')} rules={[{ required: true }]}>
            <InputNumber min={1} max={24} precision={0} />
          </Form.Item>
        ) : null}
        <Form.Item name="purpose" label={t('letters.purpose')} rules={[{ max: 500 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="addressee" label={t('letters.addressee')} rules={[{ max: 500 }]}>
          <Input />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
