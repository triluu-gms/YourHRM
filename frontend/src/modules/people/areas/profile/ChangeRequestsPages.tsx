import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Typography } from 'antd';
import { PaperClipOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { AdminUnitSelect, CodeValueSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { FilePickButton } from '../compliance/evidence';
import { CodeLists } from '../person/api';
import { CHANGE_REQUEST_TYPES, ProfileCodeLists, profileApi, type ChangeRequestType, type ChangeRequestView } from './api';
import { EmergencyContactsTable } from './EmergencyContactsTab';
import { useCancelChangeRequest, useChangeRequests, useMyChangeRequests, useMyEmergencyContacts, useSubmitChangeRequest } from './queries';
import './i18n';

const STATUSES = ['PENDING_APPROVAL', 'APPLIED', 'REJECTED', 'CANCELLED', 'FAILED'];

/** "key: value" lines of the proposed values (dates and codes shown as entered; a national id arrives masked). */
function ChangesCell({ r }: { r: ChangeRequestView }) {
  const { t } = useTranslation('people-profile');
  const entries = Object.entries(r.values ?? {}).filter(([, v]) => v !== null && v !== undefined && v !== '');
  return (
    <Space direction="vertical" size={0}>
      {entries.map(([k, v]) => (
        <Typography.Text key={k}>
          {t(`requests.fields.${k}`, { defaultValue: k })}: {String(v)}
        </Typography.Text>
      ))}
    </Space>
  );
}

/** HR list of personal data change requests (BR-PPL-022); decisions are taken in the workflow inbox. */
export function ChangeRequestsPage() {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const [status, setStatus] = useState<string | undefined>('PENDING_APPROVAL');
  const query = useChangeRequests(status);
  const statuses = t('requests.statuses', { returnObjects: true }) as Record<string, string>;

  const openEvidence = async (r: ChangeRequestView) => {
    try {
      const link = await profileApi.evidenceLink(r.id);
      window.open(link.url, '_blank', 'noopener');
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('requests.title')} subTitle={t('requests.intro')}>
        <Select
          aria-label={t('requests.status')}
          allowClear
          style={{ width: 220 }}
          placeholder={t('requests.allStatuses')}
          value={status}
          onChange={setStatus}
          options={STATUSES.map((s) => ({ value: s, label: statuses[s] }))}
        />
      </PageHeader>
      <DataTable<ChangeRequestView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('requests.empty') }}
        columns={[
          { title: t('requests.employee'), key: 'employee', render: (_, r) => `${r.employeeNo ?? ''} – ${r.fullName ?? ''}` },
          { title: t('requests.type'), dataIndex: 'requestType', render: (v: string) => t(`requests.types.${v}`, { defaultValue: v }) },
          { title: t('requests.changes'), key: 'changes', render: (_, r) => <ChangesCell r={r} /> },
          { title: t('requests.effectiveDate'), dataIndex: 'effectiveDate', render: (v: string | null) => formatDate(v) },
          { title: t('requests.submittedAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          {
            title: t('requests.status'),
            dataIndex: 'status',
            render: (s: string, r) => (
              <Space direction="vertical" size={0}>
                <StatusTag status={s} labels={statuses} />
                {r.decisionNote ? <Typography.Text type="secondary">{r.decisionNote}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            title: t('requests.evidence'),
            key: 'evidence',
            render: (_, r) =>
              r.evidenceDocumentId ? (
                <Button type="link" size="small" icon={<PaperClipOutlined />} onClick={() => void openEvidence(r)}>
                  {t('requests.evidence')}
                </Button>
              ) : (
                '—'
              ),
          },
        ]}
      />
    </div>
  );
}

/** ESS "My change requests" (BR-PPL-022): submit, follow and withdraw; own emergency contacts shown read-only. */
export function MyChangeRequestsPage() {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const query = useMyChangeRequests();
  const contacts = useMyEmergencyContacts();
  const canRequest = usePermission(P.ESS_REQUEST);
  const cancel = useCancelChangeRequest();
  const [open, setOpen] = useState(false);
  const statuses = t('requests.statuses', { returnObjects: true }) as Record<string, string>;

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      <PageHeader title={t('requests.myTitle')} subTitle={t('requests.myIntro')}>
        {canRequest ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('requests.new')}
          </Button>
        ) : null}
      </PageHeader>
      <DataTable<ChangeRequestView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('requests.empty') }}
        columns={[
          { title: t('requests.type'), dataIndex: 'requestType', render: (v: string) => t(`requests.types.${v}`, { defaultValue: v }) },
          { title: t('requests.changes'), key: 'changes', render: (_, r) => <ChangesCell r={r} /> },
          { title: t('requests.submittedAt'), dataIndex: 'createdAt', render: (v: string) => formatDate(v) },
          {
            title: t('requests.status'),
            dataIndex: 'status',
            render: (s: string, r) => (
              <Space direction="vertical" size={0}>
                <StatusTag status={s} labels={statuses} />
                {r.decisionNote ? <Typography.Text type="secondary">{r.decisionNote}</Typography.Text> : null}
              </Space>
            ),
          },
          {
            key: 'actions',
            render: (_, r) =>
              r.status === 'PENDING_APPROVAL' ? (
                <ConfirmButton
                  type="link"
                  size="small"
                  danger
                  title={t('requests.cancelConfirm')}
                  onConfirm={async () => {
                    try {
                      await cancel.mutateAsync(r.id);
                      fb.done(t('requests.cancelled'));
                    } catch (e) {
                      fb.failed(e);
                    }
                  }}
                >
                  {t('requests.cancel')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
      <Card size="small" title={t('emergency.title')}>
        <EmergencyContactsTable data={contacts.data} isLoading={contacts.isLoading} error={contacts.error} />
      </Card>
      <RequestDrawer open={open} onClose={() => setOpen(false)} />
    </Space>
  );
}

type Values = Record<string, unknown> & { requestType: ChangeRequestType; effectiveDate?: Dayjs | null; note?: string };

/** Fields of one request type, as the backend expects them in `values` (`PersonalChangeRequestService.write`). */
function TypeFields({ type }: { type: ChangeRequestType | undefined }) {
  const { t } = useTranslation('people-profile');
  const f = (k: string) => t(`requests.fields.${k}`);
  const req = { required: true, whitespace: true, message: t('requests.required') };
  const province = Form.useWatch('provinceCode');
  switch (type) {
    case 'CONTACT':
      return (
        <>
          <Form.Item name="contactType" label={f('contactType')} rules={[{ required: true, message: t('requests.required') }]}>
            <Select options={['MOBILE', 'HOME_PHONE', 'PERSONAL_EMAIL', 'OTHER'].map((v) => ({ value: v, label: t(`requests.contactTypes.${v}`) }))} />
          </Form.Item>
          <Form.Item name="value" label={f('value')} rules={[req, { max: 254 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="primary" valuePropName="checked">
            <Checkbox>{f('primary')}</Checkbox>
          </Form.Item>
        </>
      );
    case 'EMERGENCY_CONTACT':
      return (
        <>
          <Form.Item name="fullName" label={f('fullName')} rules={[req, { max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="relationshipCode" label={f('relationshipCode')}>
            <CodeValueSelect list={ProfileCodeLists.RELATIONSHIP} allowClear />
          </Form.Item>
          <Form.Item name="phone" label={f('phone')} rules={[req, { max: 30 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="email" label={f('email')} rules={[{ type: 'email' }, { max: 254 }]}>
            <Input />
          </Form.Item>
        </>
      );
    case 'ADDRESS':
      return (
        <>
          <Form.Item name="addressType" label={f('addressType')} rules={[{ required: true, message: t('requests.required') }]}>
            <Select options={['CURRENT', 'TEMPORARY', 'PERMANENT'].map((v) => ({ value: v, label: t(`requests.addressTypes.${v}`) }))} />
          </Form.Item>
          <Form.Item name="provinceCode" label={f('provinceCode')}>
            <AdminUnitSelect allowClear />
          </Form.Item>
          <Form.Item name="communeCode" label={f('communeCode')}>
            <AdminUnitSelect parent={(province as string | undefined) ?? null} allowClear disabled={!province} />
          </Form.Item>
          <Form.Item name="addressLine" label={f('addressLine')} rules={[req, { max: 500 }]}>
            <Input />
          </Form.Item>
        </>
      );
    case 'NAME':
      return (
        <>
          <Form.Item name="familyName" label={f('familyName')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="middleName" label={f('middleName')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="givenName" label={f('givenName')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="preferredName" label={f('preferredName')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
        </>
      );
    case 'IDENTITY':
      return (
        <Form.Item name="nationalId" label={f('nationalId')} rules={[req, { pattern: /^\d{12}$/, message: t('requests.required') }]}>
          <Input autoComplete="off" maxLength={12} />
        </Form.Item>
      );
    case 'EDUCATION':
      return (
        <>
          <Form.Item name="qualificationLevelCode" label={f('qualificationLevelCode')} rules={[{ required: true, message: t('requests.required') }]}>
            <CodeValueSelect list={CodeLists.QUALIFICATION_LEVEL} />
          </Form.Item>
          <Form.Item name="fieldOfStudy" label={f('fieldOfStudy')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="institutionName" label={f('institutionName')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="graduationYear" label={f('graduationYear')}>
            <InputNumber min={1950} max={2100} precision={0} />
          </Form.Item>
        </>
      );
    case 'CERTIFICATE':
      return (
        <>
          <Form.Item name="certificateTypeCode" label={f('certificateTypeCode')} rules={[{ required: true, message: t('requests.required') }]}>
            <CodeValueSelect list={ProfileCodeLists.CERTIFICATE_TYPE} />
          </Form.Item>
          <Form.Item name="name" label={f('name')} rules={[req, { max: 300 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="issuer" label={f('issuer')} rules={[{ max: 300 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="certificateNo" label={f('certificateNo')} rules={[{ max: 64 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="issueDate" label={f('issueDate')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="expiryDate" label={f('expiryDate')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
        </>
      );
    default:
      return null;
  }
}

function RequestDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const submitMutation = useSubmitChangeRequest();
  const [evidence, setEvidence] = useState<File | null>(null);
  const type = Form.useWatch('requestType', form);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    submitMutation.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const close = () => {
    setEvidence(null);
    onClose();
  };

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const { requestType, effectiveDate, note, ...rest } = v;
    const values: Record<string, unknown> = {};
    for (const [k, val] of Object.entries(rest)) {
      if (val === undefined || val === null || val === '') continue;
      values[k] = typeof val === 'object' && 'format' in (val as object) ? toIsoDate(val as Dayjs) : typeof val === 'string' ? val.trim() : val;
    }
    try {
      const r = await submitMutation.mutateAsync({
        body: { requestType, effectiveDate: toIsoDate(effectiveDate), values, note: note?.trim() || null },
        evidence,
      });
      fb.done(r.status === 'APPLIED' ? t('requests.applied') : t('requests.submitted'));
      close();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={close}
      title={t('requests.new')}
      onSubmit={() => void submit()}
      submitting={submitMutation.isPending}
      error={submitMutation.error}
      width={520}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="requestType" label={t('requests.type')} rules={[{ required: true, message: t('requests.typeRequired') }]}>
          <Select options={CHANGE_REQUEST_TYPES.map((v) => ({ value: v, label: t(`requests.types.${v}`) }))} />
        </Form.Item>
        <TypeFields type={type} />
        {type === 'ADDRESS' ? (
          <Form.Item name="effectiveDate" label={t('requests.effectiveDate')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
        ) : null}
        <Form.Item name="note" label={t('requests.note')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item label={t('requests.evidence')} extra={t('requests.evidenceHint')}>
          <Space>
            <FilePickButton onFile={setEvidence}>{t('requests.evidence')}</FilePickButton>
            {evidence ? <Typography.Text>{evidence.name}</Typography.Text> : null}
          </Space>
        </Form.Item>
      </Form>
      {type === 'IDENTITY' ? <Alert type="info" showIcon message={t('requests.evidenceHint')} /> : null}
    </FormDrawer>
  );
}
