import { useMemo, useState } from 'react';
import { Alert, Button, Card, Empty, Form, Input, List, Select, Space, Spin, Tag, Typography } from 'antd';
import { DownloadOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, localizedName } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { DSR_TYPES, EXPORT_TYPES, type DsrType, type DsrView, type SelfRequest, type SubjectConsent } from './api';
import {
  useGiveConsent,
  useMyConsents,
  useMyExport,
  useMyRequests,
  useOpenRequest,
  useWithdrawConsent,
} from './queries';
import { ESS_NS } from './i18n';

const DSR_STATUSES = ['RECEIVED', 'VERIFYING', 'APPROVED', 'IN_PROGRESS', 'COMPLETED', 'REJECTED'] as const;
const DSR_COLOURS: Record<string, string> = {
  RECEIVED: 'blue',
  VERIFYING: 'blue',
  APPROVED: 'cyan',
  IN_PROGRESS: 'gold',
  COMPLETED: 'green',
  REJECTED: 'red',
};

/** Notice title/body in the UI language, the Vietnamese text as fallback. */
function noticeText(c: SubjectConsent, english: boolean) {
  const n = c.notice;
  if (!n) return null;
  return {
    title: (english ? n.titleEn : n.titleVi) || n.titleVi,
    body: (english ? n.bodyEn : n.bodyVi) || n.bodyVi,
  };
}

/**
 * My privacy (US-SAAS-041/042): the consent per purpose with the notice in force, give or withdraw it, open a data
 * subject request about myself, follow its status and deadline, and download my export once it is assembled. The
 * subject is always the signed-in person (SELF scope); the backend never takes an id from the page.
 */
export function MyPrivacyPage() {
  const { t } = useTranslation(ESS_NS);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const consents = useMyConsents();

  return (
    <div style={{ maxWidth: 880 }}>
      <PageHeader title={t('privacy.title')} subTitle={t('privacy.subtitle')} />

      <Typography.Title level={4}>{t('privacy.consents.title')}</Typography.Title>
      {consents.error ? <ProblemAlert error={consents.error} style={{ marginBottom: 16 }} /> : null}
      {consents.isLoading ? <Spin /> : null}
      {consents.data && consents.data.length === 0 ? <Empty description={t('privacy.consents.empty')} /> : null}
      {consents.data?.map((c) => <ConsentCard key={c.purposeCode} consent={c} />)}

      <div
        style={{
          display: 'flex',
          flexWrap: 'wrap',
          gap: 8,
          alignItems: 'center',
          justifyContent: 'space-between',
          margin: '24px 0 12px',
        }}
      >
        <Typography.Title level={4} style={{ margin: 0 }}>
          {t('privacy.requests.title')}
        </Typography.Title>
        <PermissionGate anyOf={P.PRIVACY_SELF}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setDrawerOpen(true)}>
            {t('privacy.requests.new')}
          </Button>
        </PermissionGate>
      </div>
      <Typography.Paragraph type="secondary">{t('privacy.requests.hint')}</Typography.Paragraph>
      <RequestList />

      {drawerOpen ? (
        <NewRequestDrawer consents={consents.data ?? []} onClose={() => setDrawerOpen(false)} />
      ) : null}
    </div>
  );
}

function ConsentCard({ consent: c }: { consent: SubjectConsent }) {
  const { t, i18n } = useTranslation(ESS_NS);
  const feedback = useFeedback();
  const give = useGiveConsent();
  const withdraw = useWithdrawConsent();
  const english = i18n.language.startsWith('en');
  const text = noticeText(c, english);
  const current = c.current;

  const stateTag = c.consented ? (
    <Tag color="green">{t('privacy.consents.state.GIVEN')}</Tag>
  ) : current?.status === 'WITHDRAWN' ? (
    <Tag>{t('privacy.consents.state.WITHDRAWN')}</Tag>
  ) : (
    <Tag color="default">{t('privacy.consents.state.NONE')}</Tag>
  );
  const canGive = !!c.notice && (!c.consented || c.reconsentRequired);

  return (
    <Card
      size="small"
      style={{ marginBottom: 12 }}
      title={<span style={{ whiteSpace: 'normal' }}>{localizedName(c, i18n.language)}</span>}
      extra={
        <Space size={4} wrap>
          {stateTag}
          {c.reconsentRequired ? <Tag color="orange">{t('privacy.consents.reconsent')}</Tag> : null}
        </Space>
      }
    >
      {text && c.notice ? (
        <>
          <Typography.Text strong>{text.title}</Typography.Text>
          <div>
            <Typography.Text type="secondary">
              {t('privacy.consents.noticeVersion', {
                version: c.notice.versionNo,
                date: formatDate(c.notice.validFrom),
              })}
            </Typography.Text>
          </div>
          <Typography.Paragraph
            style={{ whiteSpace: 'pre-line', marginTop: 8 }}
            ellipsis={{ rows: 4, expandable: true, symbol: t('privacy.consents.readMore') }}
          >
            {text.body}
          </Typography.Paragraph>
        </>
      ) : (
        <Alert type="info" showIcon message={t('privacy.consents.noNotice')} style={{ marginBottom: 8 }} />
      )}

      {current?.status === 'GIVEN' && current.givenAt ? (
        <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
          {t('privacy.consents.givenOn', {
            date: formatDateTime(current.givenAt),
            version: current.noticeVersion ?? '—',
          })}
        </Typography.Paragraph>
      ) : null}
      {current?.status === 'WITHDRAWN' && current.withdrawnAt ? (
        <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
          {t('privacy.consents.withdrawnOn', { date: formatDateTime(current.withdrawnAt) })}
        </Typography.Paragraph>
      ) : null}

      {give.error ? <ProblemAlert error={give.error} style={{ marginBottom: 8 }} /> : null}
      {withdraw.error ? <ProblemAlert error={withdraw.error} style={{ marginBottom: 8 }} /> : null}

      <PermissionGate anyOf={P.PRIVACY_SELF}>
        <Space wrap>
          {canGive && c.notice ? (
            <Button
              type="primary"
              loading={give.isPending}
              onClick={() =>
                give
                  .mutateAsync({ purpose: c.purposeCode, noticeVersion: c.notice!.versionNo })
                  .then(() => feedback.done(t('privacy.consents.given')), () => undefined)
              }
            >
              {t('privacy.consents.give', { version: c.notice.versionNo })}
            </Button>
          ) : null}
          {c.consented ? (
            <ConfirmButton
              loading={withdraw.isPending}
              title={t('privacy.consents.withdrawConfirm')}
              onConfirm={() =>
                withdraw
                  .mutateAsync(c.purposeCode)
                  .then(() => feedback.done(t('privacy.consents.withdrawn')), () => undefined)
              }
            >
              {t('privacy.consents.withdraw')}
            </ConfirmButton>
          ) : null}
        </Space>
      </PermissionGate>
    </Card>
  );
}

function RequestList() {
  const { t } = useTranslation(ESS_NS);
  const requests = useMyRequests();
  const download = useMyExport();
  const feedback = useFeedback();
  const statusLabels = useMemo(
    () => Object.fromEntries(DSR_STATUSES.map((s) => [s, t(`privacy.requests.status.${s}`)])),
    [t],
  );

  if (requests.error) return <ProblemAlert error={requests.error} />;
  const onDownload = (id: string) =>
    download.mutateAsync(id).then((link) => {
      window.open(link.url, '_blank', 'noopener');
    }, feedback.failed);

  return (
    <List<DsrView>
      loading={requests.isLoading}
      dataSource={requests.data ?? []}
      locale={{ emptyText: <Empty description={t('privacy.requests.empty')} /> }}
      renderItem={({ request: r, overdue, dueSoon, legalHolds }) => {
        const exportType = EXPORT_TYPES.includes(r.requestType);
        const open = r.status !== 'COMPLETED' && r.status !== 'REJECTED';
        return (
          <List.Item key={r.id} style={{ display: 'block' }}>
            <Space size={[8, 4]} wrap style={{ marginBottom: 4 }}>
              <Typography.Text strong>{t(`privacy.requests.type.${r.requestType}`, { defaultValue: r.requestType })}</Typography.Text>
              <Tag color={DSR_COLOURS[r.status] ?? 'default'}>{statusLabels[r.status] ?? r.status}</Tag>
              {open && overdue ? <Tag color="red">{t('privacy.requests.overdue')}</Tag> : null}
              {open && !overdue && dueSoon ? <Tag color="gold">{t('privacy.requests.dueSoon')}</Tag> : null}
            </Space>
            <div>
              <Typography.Text type="secondary">
                {t('privacy.requests.dates', { received: formatDate(r.receivedAt), due: formatDate(r.dueAt) })}
              </Typography.Text>
            </div>
            {r.description ? (
              <Typography.Paragraph style={{ margin: '4px 0', whiteSpace: 'pre-line' }}>{r.description}</Typography.Paragraph>
            ) : null}
            {r.status === 'REJECTED' && r.decisionNote ? (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 4 }}
                message={t('privacy.requests.rejectedBecause', { note: r.decisionNote })}
              />
            ) : null}
            {legalHolds.length > 0 ? (
              <Typography.Paragraph type="secondary" style={{ margin: '4px 0' }}>
                {t('privacy.requests.legalHolds', { count: legalHolds.length })}
              </Typography.Paragraph>
            ) : null}
            {exportType && r.exportObjectKey ? (
              <PermissionGate anyOf={P.PRIVACY_SELF}>
                <Button
                  style={{ marginTop: 4 }}
                  icon={<DownloadOutlined />}
                  loading={download.isPending && download.variables === r.id}
                  onClick={() => void onDownload(r.id)}
                >
                  {t('privacy.requests.download')}
                </Button>
              </PermissionGate>
            ) : exportType && open && r.status !== 'RECEIVED' && r.status !== 'VERIFYING' ? (
              <Typography.Text type="secondary">{t('privacy.requests.exportPreparing')}</Typography.Text>
            ) : null}
          </List.Item>
        );
      }}
    />
  );
}

function NewRequestDrawer({ consents, onClose }: { consents: SubjectConsent[]; onClose: () => void }) {
  const { t, i18n } = useTranslation(ESS_NS);
  const [form] = Form.useForm<SelfRequest>();
  const feedback = useFeedback();
  const open = useOpenRequest();
  const type = Form.useWatch('requestType', form) as DsrType | undefined;
  const consented = consents.filter((c) => c.consented);

  const onSubmit = async () => {
    const values = await form.validateFields();
    const body: SelfRequest = {
      requestType: values.requestType,
      purposeCode: values.requestType === 'WITHDRAW_CONSENT' ? values.purposeCode : null,
      description: values.description?.trim() || null,
    };
    await open.mutateAsync(body).then(() => {
      feedback.created();
      onClose();
    }, () => undefined);
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={t('privacy.requests.new')}
      onSubmit={() => void onSubmit()}
      submitting={open.isPending}
      submitLabel={t('privacy.requests.submit')}
      error={open.error}
      width={Math.min(560, window.innerWidth)}
    >
      <Form form={form} layout="vertical" requiredMark="optional">
        <Form.Item
          name="requestType"
          label={t('privacy.requests.typeLabel')}
          rules={[{ required: true, message: t('privacy.requests.typeRequired') }]}
          extra={type ? t(`privacy.requests.typeHelp.${type}`) : undefined}
        >
          <Select
            options={DSR_TYPES.map((v) => ({ value: v, label: t(`privacy.requests.type.${v}`) }))}
            placeholder={t('privacy.requests.typePlaceholder')}
          />
        </Form.Item>
        {type === 'WITHDRAW_CONSENT' ? (
          <Form.Item
            name="purposeCode"
            label={t('privacy.requests.purpose')}
            rules={[{ required: true, message: t('privacy.requests.purposeRequired') }]}
          >
            <Select
              options={consented.map((c) => ({ value: c.purposeCode, label: localizedName(c, i18n.language) }))}
              notFoundContent={t('privacy.requests.noConsents')}
            />
          </Form.Item>
        ) : null}
        <Form.Item
          name="description"
          label={t('privacy.requests.description')}
          rules={type === 'RECTIFY' || type === 'OBJECT' ? [{ required: true, message: t('privacy.requests.descriptionRequired') }] : []}
        >
          <Input.TextArea rows={4} maxLength={2000} showCount />
        </Form.Item>
        <Typography.Paragraph type="secondary">{t('privacy.requests.deadlineHint')}</Typography.Paragraph>
      </Form>
    </FormDrawer>
  );
}
