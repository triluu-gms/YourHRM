import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Tag, Typography } from 'antd';
import { PlusOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { applyFieldErrors, CodeLabel, CodeValueSelect, fromIsoDate, toIsoDate, type ProfileTabProps } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { DocumentLink } from '../compliance/evidence';
import { PersonLink } from '../compliance/PersonLink';
import { ProfileCodeLists, type CertificateView, type ExpiringCertificate, type VerificationView } from './api';
import {
  useCertificates,
  useExpiringCertificates,
  useRevokeCertificate,
  useSafetyTraining,
  useSaveCertificate,
  useVerifications,
  useVerify,
  useVneidCapabilities,
} from './queries';
import './i18n';

/**
 * Employee-profile tab "Certificates" (BR-PPL-019): certificates and practising licences with expiry, the OSH
 * training requirement of the employee, and the VNeID identity checks (BR-PPL-012).
 */
export function CertificatesTab({ personId, profile }: ProfileTabProps) {
  const { t } = useTranslation('people-profile');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const canUpdate = usePermission(P.PERSON_UPDATE) && !profile.person.anonymised;
  const query = useCertificates(personId);
  const safety = useSafetyTraining(personId);
  const revoke = useRevokeCertificate(personId);
  const [editing, setEditing] = useState<CertificateView | 'new' | null>(null);
  const statuses = t('certificates.statuses', { returnObjects: true }) as Record<string, string>;

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      {safety.data?.required ? (
        <Alert
          type={safety.data.valid ? 'success' : 'warning'}
          showIcon
          icon={<SafetyCertificateOutlined />}
          message={
            safety.data.valid
              ? t('certificates.safetyValid', { date: formatDate(safety.data.validUntil) })
              : `${t('certificates.safetyRequired')} ${t('certificates.safetyMissing')}`
          }
          description={safety.data.reasons.map((r) => t(`certificates.reasons.${r}`, { defaultValue: r })).join(', ')}
        />
      ) : null}
      <div>
        {canUpdate ? (
          <div style={{ textAlign: 'right', marginBottom: 12 }}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('certificates.add')}
            </Button>
          </div>
        ) : null}
        <DataTable<CertificateView>
          size="small"
          data={query.data}
          isLoading={query.isLoading}
          error={query.error}
          locale={{ emptyText: t('certificates.empty') }}
          columns={[
            {
              title: t('certificates.type'),
              dataIndex: 'certificateTypeCode',
              render: (c: string) => <CodeLabel list={ProfileCodeLists.CERTIFICATE_TYPE} code={c} />,
            },
            {
              title: t('certificates.name'),
              dataIndex: 'name',
              render: (v: string, c) => (
                <>
                  {v} {c.safetyTraining ? <Tag color="blue">{t('certificates.safetyTraining')}</Tag> : null}
                </>
              ),
            },
            { title: t('certificates.issuer'), dataIndex: 'issuer', render: (v: string | null) => v ?? '—' },
            { title: t('certificates.number'), dataIndex: 'certificateNo', render: (v: string | null) => v ?? '—' },
            { title: t('certificates.issueDate'), dataIndex: 'issueDate', render: (v: string | null) => formatDate(v) },
            { title: t('certificates.expiryDate'), dataIndex: 'expiryDate', render: (v: string | null) => formatDate(v) },
            { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={statuses} /> },
            {
              title: t('certificates.scan'),
              dataIndex: 'scanDocumentId',
              render: (id: UUID | null) => (id ? <DocumentLink documentId={id} /> : '—'),
            },
            {
              title: tc('field.actions'),
              key: 'actions',
              render: (_, c) =>
                canUpdate && c.status !== 'REVOKED' ? (
                  <Space size={0}>
                    <Button type="link" size="small" onClick={() => setEditing(c)}>
                      {tc('action.edit')}
                    </Button>
                    <ConfirmButton
                      type="link"
                      size="small"
                      danger
                      title={t('certificates.revokeConfirm')}
                      onConfirm={async () => {
                        try {
                          await revoke.mutateAsync({ id: c.id, version: c.version });
                          fb.done(t('certificates.revoked'));
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {t('certificates.revoke')}
                    </ConfirmButton>
                  </Space>
                ) : null,
            },
          ]}
        />
      </div>
      <VerificationCard personId={personId} canVerify={canUpdate} />
      <CertificateDrawer personId={personId} editing={editing} onClose={() => setEditing(null)} />
    </Space>
  );
}

interface CertificateValues {
  certificateTypeCode: string;
  name: string;
  issuer?: string;
  certificateNo?: string;
  issueDate?: ReturnType<typeof fromIsoDate>;
  expiryDate?: ReturnType<typeof fromIsoDate>;
  safetyTraining?: boolean;
}

function CertificateDrawer({ personId, editing, onClose }: { personId: UUID; editing: CertificateView | 'new' | null; onClose: () => void }) {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const [form] = Form.useForm<CertificateValues>();
  const save = useSaveCertificate(personId);
  const existing = editing && editing !== 'new' ? editing : null;

  useEffect(() => {
    if (!editing) return;
    form.resetFields();
    save.reset();
    if (existing) {
      form.setFieldsValue({
        certificateTypeCode: existing.certificateTypeCode,
        name: existing.name,
        issuer: existing.issuer ?? undefined,
        certificateNo: existing.certificateNo ?? undefined,
        issueDate: fromIsoDate(existing.issueDate),
        expiryDate: fromIsoDate(existing.expiryDate),
        safetyTraining: existing.safetyTraining,
      });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [editing, form]);

  const submit = async () => {
    let v: CertificateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: existing?.id,
        version: existing?.version,
        certificate: {
          certificateTypeCode: v.certificateTypeCode,
          name: v.name.trim(),
          issuer: v.issuer?.trim() || null,
          certificateNo: v.certificateNo?.trim() || null,
          issueDate: toIsoDate(v.issueDate),
          expiryDate: toIsoDate(v.expiryDate),
          safetyTraining: !!v.safetyTraining,
        },
      });
      fb.saved(t('certificates.saved'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer
      open={editing !== null}
      onClose={onClose}
      title={existing ? t('certificates.edit') : t('certificates.add')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={480}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="certificateTypeCode" label={t('certificates.type')} rules={[{ required: true, message: t('certificates.typeRequired') }]}>
          <CodeValueSelect list={ProfileCodeLists.CERTIFICATE_TYPE} />
        </Form.Item>
        <Form.Item name="name" label={t('certificates.name')} rules={[{ required: true, whitespace: true, message: t('certificates.nameRequired') }, { max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="issuer" label={t('certificates.issuer')} rules={[{ max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="certificateNo" label={t('certificates.number')} rules={[{ max: 64 }]}>
          <Input />
        </Form.Item>
        <Space size="large">
          <Form.Item name="issueDate" label={t('certificates.issueDate')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="expiryDate" label={t('certificates.expiryDate')}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
        </Space>
        <Form.Item name="safetyTraining" valuePropName="checked">
          <Checkbox>{t('certificates.safetyTraining')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function VerificationCard({ personId, canVerify }: { personId: UUID; canVerify: boolean }) {
  const { t } = useTranslation('people-profile');
  const fb = useFeedback();
  const query = useVerifications(personId);
  const caps = useVneidCapabilities();
  const verify = useVerify(personId);
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{ method: string; capturedData: string }>();
  const available = caps.data?.vneidAvailable ?? false;
  const outcomeColour: Record<string, string> = { VERIFIED: 'green', MISMATCH: 'orange', FAILED: 'red' };

  const submit = async () => {
    let v: { method: string; capturedData: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await verify.mutateAsync({ method: v.method, capturedData: v.capturedData.trim() });
      fb.done(t('verification.done'));
      setOpen(false);
    } catch {
      // shown by the drawer
    }
  };

  return (
    <Card
      size="small"
      title={t('verification.title')}
      extra={
        canVerify ? (
          <Button
            size="small"
            disabled={!available}
            title={available ? undefined : t('verification.unavailable')}
            onClick={() => {
              form.resetFields();
              form.setFieldsValue({ method: 'VNEID_QR' });
              verify.reset();
              setOpen(true);
            }}
          >
            {t('verification.verify')}
          </Button>
        ) : null
      }
    >
      <DataTable<VerificationView>
        size="small"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('verification.empty') }}
        columns={[
          { title: t('verification.verifiedAt'), dataIndex: 'verifiedAt', render: (v: string) => formatDateTime(v) },
          { title: t('verification.method'), dataIndex: 'method', render: (m: string) => t(`verification.methods.${m}`, { defaultValue: m }) },
          { title: t('verification.level'), dataIndex: 'assuranceLevel', align: 'right' },
          {
            title: t('verification.outcome'),
            dataIndex: 'outcome',
            render: (o: string) => <Tag color={outcomeColour[o]}>{t(`verification.outcomes.${o}`, { defaultValue: o })}</Tag>,
          },
          {
            title: t('verification.mismatched'),
            dataIndex: 'mismatchedFields',
            render: (f: string[], v) => (f.length ? f.join(', ') : (v.failureReason ?? '—')),
          },
        ]}
      />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('verification.verify')}
        onSubmit={() => void submit()}
        submitting={verify.isPending}
        error={verify.error}
        width={480}
      >
        <Form form={form} layout="vertical">
          <Form.Item name="method" label={t('verification.method')} rules={[{ required: true }]}>
            <Select options={(caps.data?.methods ?? ['VNEID_QR']).map((m) => ({ value: m, label: t(`verification.methods.${m}`, { defaultValue: m }) }))} />
          </Form.Item>
          <Form.Item
            name="capturedData"
            label={t('verification.capturedData')}
            rules={[{ required: true, whitespace: true, message: t('verification.capturedRequired') }, { max: 20000 }]}
          >
            <Input.TextArea rows={3} autoComplete="off" />
          </Form.Item>
        </Form>
      </FormDrawer>
    </Card>
  );
}

/** Certificates of in-scope employees expiring within N days (BR-PPL-019). */
export function ExpiringCertificatesPage() {
  const { t } = useTranslation('people-profile');
  const [days, setDays] = useState(60);
  const query = useExpiringCertificates(days);
  return (
    <div>
      <PageHeader title={t('certificates.expiringTitle')}>
        <Space>
          <Typography.Text>{t('certificates.withinDays')}</Typography.Text>
          <InputNumber aria-label={t('certificates.withinDays')} min={0} max={3660} precision={0} value={days} onChange={(v) => setDays(v ?? 60)} />
        </Space>
      </PageHeader>
      <DataTable<ExpiringCertificate>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('certificates.employee'), key: 'person', render: (_, c) => <PersonLink personId={c.personId} name={c.fullName} /> },
          { title: t('certificates.type'), dataIndex: 'certificateTypeCode', render: (c: string) => <CodeLabel list={ProfileCodeLists.CERTIFICATE_TYPE} code={c} /> },
          {
            title: t('certificates.name'),
            dataIndex: 'name',
            render: (v: string, c) => (
              <>
                {v} {c.safetyTraining ? <Tag color="blue">{t('certificates.safetyTraining')}</Tag> : null}
              </>
            ),
          },
          { title: t('certificates.expiryDate'), dataIndex: 'expiryDate', render: (v: string) => formatDate(v) },
          {
            title: t('certificates.daysLeft'),
            dataIndex: 'daysLeft',
            align: 'right',
            render: (d: number) => <Tag color={d < 0 ? 'red' : d <= 15 ? 'red' : d <= 30 ? 'orange' : 'gold'}>{d}</Tag>,
          },
        ]}
      />
    </div>
  );
}

