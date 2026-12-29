import { useEffect, useState } from 'react';
import { Alert, Button, Card, ColorPicker, Descriptions, Form, Input, Space, Table, Tag, Typography, Upload } from 'antd';
import { CheckCircleTwoTone, CloseCircleTwoTone, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import {
  LOGO_TYPES,
  MAX_LOGO_BYTES,
  logoUrl,
  whiteLabelApi,
  type AddOnAccess,
  type CustomDomainView,
  type DnsRecord,
  type SenderDomainView,
} from './api';
import { useWhiteLabelChange, useWhiteLabelSettings } from './queries';
import { WHITE_LABEL_NS } from './i18n';

const STATUS_COLOR: Record<string, string> = {
  PENDING: 'blue',
  VERIFIED: 'cyan',
  ACTIVE: 'green',
  FAILED: 'red',
  NONE: 'default',
  ISSUED: 'green',
  EXPIRING: 'orange',
};

/** White-label (BR-SAAS-029) and custom domain (BR-SAAS-030): branding, sender domain, custom host name. */
export function WhiteLabelPage() {
  const { t } = useTranslation(WHITE_LABEL_NS);
  const { data, isLoading } = useWhiteLabelSettings();
  const canEdit = usePermission(P.WHITE_LABEL_UPDATE);
  return (
    <>
      <PageHeader title={t('title')} subTitle={t('subTitle')} />
      {isLoading || !data ? null : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <BrandingCard access={data.whiteLabel} canEdit={canEdit} settings={data} />
          <SenderDomainCard access={data.whiteLabel} canEdit={canEdit} domain={data.senderDomain ?? null} />
          <CustomDomainCard
            access={data.customDomain}
            canEdit={canEdit}
            domain={data.customDomainSettings ?? null}
            defaultHost={data.defaultHost ?? null}
          />
        </Space>
      )}
    </>
  );
}

function AddOnNotice({ access }: { access: AddOnAccess }) {
  const { t } = useTranslation(WHITE_LABEL_NS);
  if (access === 'ENABLED') return null;
  return <Alert type={access === 'READ_ONLY' ? 'warning' : 'info'} showIcon message={t(`addOn.${access}`)} style={{ marginBottom: 12 }} />;
}

function BrandingCard({
  access,
  canEdit,
  settings,
}: {
  access: AddOnAccess;
  canEdit: boolean;
  settings: { branding?: { productName?: string | null; primaryColor?: string | null; hasLogo: boolean; logoVersion?: string | null } | null };
}) {
  const { t } = useTranslation(WHITE_LABEL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ productName?: string; primaryColor?: string }>();
  const save = useWhiteLabelChange(whiteLabelApi.saveBranding);
  const upload = useWhiteLabelChange(whiteLabelApi.uploadLogo);
  const removeLogo = useWhiteLabelChange(() => whiteLabelApi.removeLogo());
  const reset = useWhiteLabelChange(() => whiteLabelApi.resetBranding());
  const b = settings.branding;
  const editable = canEdit && access === 'ENABLED';
  useEffect(() => {
    form.setFieldsValue({ productName: b?.productName ?? '', primaryColor: b?.primaryColor ?? undefined });
  }, [b?.productName, b?.primaryColor, form]);

  return (
    <Card title={t('branding.title')}>
      <AddOnNotice access={access} />
      <Form
        form={form}
        layout="vertical"
        disabled={!editable}
        onFinish={(v) =>
          save
            .mutateAsync({ productName: v.productName?.trim() || null, primaryColor: v.primaryColor || null })
            .then(() => fb.saved(), fb.failed)
        }
        style={{ maxWidth: 520 }}
      >
        <Form.Item name="productName" label={t('branding.productName')} extra={t('branding.productNameHelp')}>
          <Input maxLength={60} placeholder="YourHRM" />
        </Form.Item>
        <Form.Item
          name="primaryColor"
          label={t('branding.primaryColor')}
          extra={t('branding.primaryColorHelp')}
          getValueFromEvent={(c: { toHexString: () => string }) => c.toHexString()}
        >
          <ColorPicker disabledAlpha showText allowClear />
        </Form.Item>
        {editable ? (
          <Button type="primary" htmlType="submit" loading={save.isPending}>
            {t('save')}
          </Button>
        ) : null}
      </Form>
      <Typography.Title level={5} style={{ marginTop: 24 }}>
        {t('branding.logo')}
      </Typography.Title>
      <Space align="center" wrap>
        {b?.hasLogo && b.logoVersion ? (
          <img src={logoUrl(b.logoVersion)} alt={t('branding.logo')} style={{ height: 48, maxWidth: 160, objectFit: 'contain' }} />
        ) : (
          <Typography.Text type="secondary">{t('branding.noLogo')}</Typography.Text>
        )}
        {editable ? (
          <Upload
            accept={LOGO_TYPES.join(',')}
            showUploadList={false}
            beforeUpload={(file) => {
              if (!LOGO_TYPES.includes(file.type) || file.size > MAX_LOGO_BYTES) {
                fb.failed(new Error(t('branding.logoRule')));
              } else {
                upload.mutateAsync(file).then(() => fb.saved(), fb.failed);
              }
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} loading={upload.isPending}>
              {t('branding.uploadLogo')}
            </Button>
          </Upload>
        ) : null}
        {editable && b?.hasLogo ? (
          <ConfirmButton title={t('branding.removeLogoConfirm')} onConfirm={() => removeLogo.mutateAsync(undefined).then(() => fb.deleted(), fb.failed)}>
            {t('branding.removeLogo')}
          </ConfirmButton>
        ) : null}
      </Space>
      <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
        {t('branding.logoRule')}
      </Typography.Paragraph>
      {canEdit && b ? (
        <ConfirmButton danger title={t('branding.resetConfirm')} onConfirm={() => reset.mutateAsync(undefined).then(() => fb.done(), fb.failed)}>
          {t('branding.reset')}
        </ConfirmButton>
      ) : null}
    </Card>
  );
}

function RecordsTable({ records }: { records: DnsRecord[] }) {
  const { t } = useTranslation(WHITE_LABEL_NS);
  return (
    <Table<DnsRecord>
      size="small"
      pagination={false}
      rowKey={(r) => `${r.type}:${r.name}`}
      dataSource={records}
      columns={[
        { title: t('dns.type'), dataIndex: 'type', width: 80 },
        { title: t('dns.name'), dataIndex: 'name', render: (v: string) => <Typography.Text copyable code>{v}</Typography.Text> },
        { title: t('dns.value'), dataIndex: 'value', render: (v: string) => <Typography.Text copyable code>{v}</Typography.Text> },
        {
          title: t('dns.found'),
          dataIndex: 'found',
          width: 90,
          render: (v: boolean) =>
            v ? <CheckCircleTwoTone twoToneColor="#1a7f37" aria-label={t('dns.yes')} /> : <CloseCircleTwoTone twoToneColor="#cf222e" aria-label={t('dns.no')} />,
        },
      ]}
    />
  );
}

function SenderDomainCard({ access, canEdit, domain }: { access: AddOnAccess; canEdit: boolean; domain: SenderDomainView | null }) {
  const { t } = useTranslation(WHITE_LABEL_NS);
  const fb = useFeedback();
  const set = useWhiteLabelChange(whiteLabelApi.setSenderDomain);
  const check = useWhiteLabelChange(() => whiteLabelApi.checkSenderDomain());
  const remove = useWhiteLabelChange(() => whiteLabelApi.removeSenderDomain());
  const [editing, setEditing] = useState(false);
  const editable = canEdit && access === 'ENABLED';
  return (
    <Card title={t('sender.title')}>
      <AddOnNotice access={access} />
      <Typography.Paragraph type="secondary">{t('sender.help')}</Typography.Paragraph>
      {domain && !editing ? (
        <>
          <Descriptions size="small" column={1} style={{ marginBottom: 12 }}>
            <Descriptions.Item label={t('sender.from')}>{domain.fromAddress}</Descriptions.Item>
            <Descriptions.Item label={t('status')}>
              <Tag color={STATUS_COLOR[domain.status]}>{t(`sender.status.${domain.status}`)}</Tag>
            </Descriptions.Item>
            {domain.lastCheckedAt ? (
              <Descriptions.Item label={t('lastChecked')}>{formatDateTime(domain.lastCheckedAt)}</Descriptions.Item>
            ) : null}
          </Descriptions>
          {domain.status === 'FAILED' ? <Alert type="error" showIcon message={t('sender.failed')} style={{ marginBottom: 12 }} /> : null}
          <RecordsTable records={domain.records} />
          {editable ? (
            <Space style={{ marginTop: 12 }}>
              <Button type="primary" loading={check.isPending} onClick={() => check.mutateAsync(undefined).catch(fb.failed)}>
                {t('checkNow')}
              </Button>
              <Button onClick={() => setEditing(true)}>{t('change')}</Button>
              <ConfirmButton danger title={t('sender.removeConfirm')} onConfirm={() => remove.mutateAsync(undefined).then(() => fb.deleted(), fb.failed)}>
                {t('remove')}
              </ConfirmButton>
            </Space>
          ) : null}
        </>
      ) : editable ? (
        <Form
          layout="inline"
          initialValues={{ domain: domain?.domain, localPart: domain?.localPart ?? 'no-reply' }}
          onFinish={(v: { domain: string; localPart?: string }) =>
            set.mutateAsync(v).then(() => {
              setEditing(false);
              fb.saved();
            }, fb.failed)
          }
        >
          <Form.Item name="localPart" label={t('sender.localPart')}>
            <Input style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="domain" label={t('sender.domain')} rules={[{ required: true }]}>
            <Input placeholder="congty.vn" style={{ width: 220 }} />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={set.isPending}>
            {t('save')}
          </Button>
          {editing ? <Button onClick={() => setEditing(false)}>{t('cancel')}</Button> : null}
        </Form>
      ) : (
        <Typography.Text type="secondary">{t('sender.none')}</Typography.Text>
      )}
    </Card>
  );
}

function CustomDomainCard({
  access,
  canEdit,
  domain,
  defaultHost,
}: {
  access: AddOnAccess;
  canEdit: boolean;
  domain: CustomDomainView | null;
  defaultHost: string | null;
}) {
  const { t } = useTranslation(WHITE_LABEL_NS);
  const fb = useFeedback();
  const set = useWhiteLabelChange(whiteLabelApi.setCustomDomain);
  const check = useWhiteLabelChange(() => whiteLabelApi.checkCustomDomain());
  const remove = useWhiteLabelChange(() => whiteLabelApi.removeCustomDomain());
  const editable = canEdit && access === 'ENABLED';
  return (
    <Card title={t('domain.title')}>
      <AddOnNotice access={access} />
      {defaultHost ? (
        <Typography.Paragraph>
          {t('domain.defaultHost')} <Typography.Text code copyable>{`https://${defaultHost}`}</Typography.Text>
        </Typography.Paragraph>
      ) : null}
      <Typography.Paragraph type="secondary">{t('domain.help')}</Typography.Paragraph>
      {domain ? (
        <>
          <Descriptions size="small" column={1} style={{ marginBottom: 12 }}>
            <Descriptions.Item label={t('domain.hostname')}>
              {domain.status === 'ACTIVE' ? (
                <Typography.Link href={domain.url} target="_blank" rel="noreferrer">
                  {domain.url}
                </Typography.Link>
              ) : (
                domain.hostname
              )}
            </Descriptions.Item>
            <Descriptions.Item label={t('status')}>
              <Tag color={STATUS_COLOR[domain.status]}>{t(`domain.status.${domain.status}`)}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t('domain.certificate')}>
              <Tag color={STATUS_COLOR[domain.certStatus]}>{t(`domain.cert.${domain.certStatus}`)}</Tag>
              {domain.certExpiresAt ? t('domain.expires', { at: formatDateTime(domain.certExpiresAt) }) : null}
            </Descriptions.Item>
            {domain.lastCheckedAt ? (
              <Descriptions.Item label={t('lastChecked')}>{formatDateTime(domain.lastCheckedAt)}</Descriptions.Item>
            ) : null}
          </Descriptions>
          {domain.status === 'FAILED' ? <Alert type="error" showIcon message={t('domain.failed')} style={{ marginBottom: 12 }} /> : null}
          <RecordsTable records={domain.records} />
          {editable ? (
            <Space style={{ marginTop: 12 }}>
              <Button type="primary" loading={check.isPending} onClick={() => check.mutateAsync(undefined).catch(fb.failed)}>
                {t('checkNow')}
              </Button>
              <ConfirmButton danger title={t('domain.removeConfirm')} onConfirm={() => remove.mutateAsync(undefined).then(() => fb.deleted(), fb.failed)}>
                {t('remove')}
              </ConfirmButton>
            </Space>
          ) : null}
        </>
      ) : editable ? (
        <Form layout="inline" onFinish={(v: { hostname: string }) => set.mutateAsync(v).then(() => fb.saved(), fb.failed)}>
          <Form.Item name="hostname" label={t('domain.hostname')} rules={[{ required: true }]}>
            <Input placeholder="hr.congty.vn" style={{ width: 260 }} />
          </Form.Item>
          <Button type="primary" htmlType="submit" loading={set.isPending}>
            {t('save')}
          </Button>
        </Form>
      ) : (
        <Typography.Text type="secondary">{t('domain.none')}</Typography.Text>
      )}
    </Card>
  );
}
