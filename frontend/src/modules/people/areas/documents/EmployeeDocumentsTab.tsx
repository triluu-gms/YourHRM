import { useEffect, useState } from 'react';
import { Button, Card, Form, Input, Select, Space, Tag, Typography } from 'antd';
import { DownloadOutlined, LockOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { ProfileTabProps } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { FilePickButton } from '../compliance/evidence';
import { documentsApi, type CategoryView, type EmployeeDocumentView, type HoldView } from './api';
import { EnvelopesCard } from './ESignature';
import {
  useAddDocumentVersion,
  useCategories,
  useHolds,
  useOpenLink,
  usePersonDocuments,
  usePlaceHold,
  useReleaseHold,
  useUploadDocument,
  useWithdrawDocument,
} from './queries';
import './i18n';

/** Category name in the UI language (falls back to the code). */
export function categoryName(categories: CategoryView[] | undefined, code: string | null | undefined, language: string): string {
  if (!code) return '';
  const c = categories?.find((x) => x.code === code);
  if (!c) return code;
  return language === 'en' && c.nameEn ? c.nameEn : c.nameVi;
}

/**
 * Employee-profile tab "Documents" (BR-PPL-133, NFR-PPL-012): the person's filed documents with retention date and
 * legal-hold flag, upload / new version / withdraw, legal holds and the e-signature requests of the person.
 */
export function EmployeeDocumentsTab({ personId, profile }: ProfileTabProps) {
  const { t, i18n } = useTranslation('people-documents');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const query = usePersonDocuments(personId);
  const categories = useCategories();
  const canManage = usePermission(P.EMPLOYEE_DOCUMENT_MANAGE) && !profile.person.anonymised;
  const canSign = usePermission(P.ESIGN_SEND);
  const [uploading, setUploading] = useState(false);
  const addVersion = useAddDocumentVersion();
  const withdraw = useWithdrawDocument();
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
    <Space direction="vertical" size="large" style={{ width: '100%' }}>
      <div>
        {canManage ? (
          <div style={{ textAlign: 'right', marginBottom: 12 }}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setUploading(true)}>
              {t('repository.upload')}
            </Button>
          </div>
        ) : null}
        <DataTable<EmployeeDocumentView>
          size="small"
          data={query.data}
          isLoading={query.isLoading}
          error={query.error}
          locale={{ emptyText: t('repository.empty') }}
          columns={[
            { title: t('common.title'), dataIndex: 'title' },
            { title: t('common.category'), dataIndex: 'categoryCode', render: (c: string) => categoryName(categories.data, c, i18n.language) },
            {
              title: t('categories.confidentiality'),
              dataIndex: 'confidentiality',
              render: (c: string) => <Tag color={c === 'RESTRICTED' ? 'red' : undefined}>{t(`confidentiality.${c}`, { defaultValue: c })}</Tag>,
            },
            { title: t('repository.versionNo'), dataIndex: 'versionNo', align: 'right' },
            {
              title: t('common.status'),
              dataIndex: 'status',
              render: (s: string, d) => (
                <Space size={4}>
                  <StatusTag status={s} labels={t('repository.statuses', { returnObjects: true }) as Record<string, string>} />
                  {d.held ? (
                    <Tag icon={<LockOutlined />} color="purple">
                      {t('repository.held')}
                    </Tag>
                  ) : null}
                </Space>
              ),
            },
            {
              title: t('repository.retentionUntil'),
              dataIndex: 'retentionUntil',
              render: (v: string | null, d) => (v ? formatDate(v) : d.status === 'PURGED' ? '—' : t('common.forever')),
            },
            {
              title: tc('field.actions'),
              key: 'actions',
              render: (_, d) =>
                d.status === 'PURGED' ? null : (
                  <Space size={0} wrap>
                    <Button
                      type="link"
                      size="small"
                      icon={<DownloadOutlined />}
                      onClick={() => void run(() => open.mutateAsync(() => documentsApi.link(d.id)))}
                    >
                      {t('common.download')}
                    </Button>
                    {canManage && d.status === 'ACTIVE' ? (
                      <>
                        <FilePickButton
                          type="link"
                          size="small"
                          accept=".pdf,.jpg,.jpeg,.png,.docx,.xlsx"
                          onFile={(file) => void run(() => addVersion.mutateAsync({ id: d.id, version: d.version, file }), t('repository.versionAdded'))}
                        >
                          {t('repository.newVersion')}
                        </FilePickButton>
                        <ConfirmButton
                          type="link"
                          size="small"
                          danger
                          title={t('repository.withdrawConfirm')}
                          onConfirm={() => run(() => withdraw.mutateAsync({ id: d.id, version: d.version }), t('repository.withdrawn'))}
                        >
                          {t('repository.withdraw')}
                        </ConfirmButton>
                      </>
                    ) : null}
                  </Space>
                ),
            },
          ]}
        />
      </div>
      <HoldsCard personId={personId} categories={categories.data} />
      {canSign ? <EnvelopesCard personId={personId} /> : null}
      <UploadDrawer personId={personId} open={uploading} onClose={() => setUploading(false)} categories={categories.data} />
    </Space>
  );
}

function UploadDrawer({
  personId,
  open,
  onClose,
  categories,
}: {
  personId: UUID;
  open: boolean;
  onClose: () => void;
  categories: CategoryView[] | undefined;
}) {
  const { t, i18n } = useTranslation('people-documents');
  const fb = useFeedback();
  const [form] = Form.useForm<{ categoryCode: string; title?: string }>();
  const [file, setFile] = useState<File | null>(null);
  const [fileMissing, setFileMissing] = useState(false);
  const upload = useUploadDocument(personId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    upload.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const close = () => {
    setFile(null);
    setFileMissing(false);
    onClose();
  };

  const submit = async () => {
    let v: { categoryCode: string; title?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (!file) {
      setFileMissing(true);
      return;
    }
    try {
      await upload.mutateAsync({ file, categoryCode: v.categoryCode, title: v.title?.trim() || undefined });
      fb.done(t('repository.uploaded'));
      close();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={close}
      title={t('repository.upload')}
      onSubmit={() => void submit()}
      submitting={upload.isPending}
      error={upload.error}
      width={480}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="categoryCode" label={t('common.category')} rules={[{ required: true, message: t('repository.categoryRequired') }]}>
          <Select
            options={(categories ?? []).filter((c) => c.active).map((c) => ({ value: c.code, label: categoryName(categories, c.code, i18n.language) }))}
          />
        </Form.Item>
        <Form.Item name="title" label={t('common.title')} rules={[{ max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item
          label={t('repository.file')}
          required
          validateStatus={fileMissing ? 'error' : undefined}
          help={fileMissing ? t('repository.fileRequired') : undefined}
        >
          <Space>
            <FilePickButton
              accept=".pdf,.jpg,.jpeg,.png,.docx,.xlsx"
              onFile={(f) => {
                setFile(f);
                setFileMissing(false);
              }}
            >
              {t('repository.file')}
            </FilePickButton>
            {file ? <Typography.Text>{file.name}</Typography.Text> : null}
          </Space>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function HoldsCard({ personId, categories }: { personId: UUID; categories: CategoryView[] | undefined }) {
  const { t, i18n } = useTranslation('people-documents');
  const query = useHolds(personId);
  const canManage = usePermission(P.LEGAL_HOLD_MANAGE);
  const [placing, setPlacing] = useState(false);
  const [releasing, setReleasing] = useState<HoldView | null>(null);

  return (
    <Card
      size="small"
      title={t('holds.title')}
      extra={
        canManage ? (
          <Button size="small" icon={<LockOutlined />} onClick={() => setPlacing(true)}>
            {t('holds.place')}
          </Button>
        ) : null
      }
    >
      <Typography.Paragraph type="secondary">{t('holds.intro')}</Typography.Paragraph>
      <DataTable<HoldView>
        size="small"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('common.category'), dataIndex: 'categoryCode', render: (c: string | null) => (c ? categoryName(categories, c, i18n.language) : t('holds.allCategories')) },
          { title: t('common.reason'), dataIndex: 'reason' },
          { title: t('holds.caseRef'), dataIndex: 'caseRef', render: (v: string | null) => v ?? '—' },
          { title: t('holds.placedAt'), dataIndex: 'placedAt', render: (v: string) => formatDateTime(v) },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (s: string) => <StatusTag status={s} labels={t('holds.statuses', { returnObjects: true }) as Record<string, string>} />,
          },
          {
            key: 'actions',
            render: (_, h) =>
              canManage && h.status === 'ACTIVE' ? (
                <Button type="link" size="small" onClick={() => setReleasing(h)}>
                  {t('holds.release')}
                </Button>
              ) : null,
          },
        ]}
      />
      <PlaceHoldDrawer personId={personId} open={placing} onClose={() => setPlacing(false)} categories={categories} />
      <ReleaseHoldDrawer hold={releasing} onClose={() => setReleasing(null)} />
    </Card>
  );
}

function PlaceHoldDrawer({
  personId,
  open,
  onClose,
  categories,
}: {
  personId: UUID;
  open: boolean;
  onClose: () => void;
  categories: CategoryView[] | undefined;
}) {
  const { t, i18n } = useTranslation('people-documents');
  const fb = useFeedback();
  const [form] = Form.useForm<{ categoryCode?: string; reason: string; caseRef?: string }>();
  const place = usePlaceHold(personId);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    place.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: { categoryCode?: string; reason: string; caseRef?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await place.mutateAsync({ categoryCode: v.categoryCode ?? null, reason: v.reason.trim(), caseRef: v.caseRef?.trim() || null });
      fb.done(t('holds.placed'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('holds.place')} onSubmit={() => void submit()} submitting={place.isPending} error={place.error} width={480}>
      <Form form={form} layout="vertical">
        <Form.Item name="categoryCode" label={t('common.category')}>
          <Select
            allowClear
            placeholder={t('holds.allCategories')}
            options={(categories ?? []).map((c) => ({ value: c.code, label: categoryName(categories, c.code, i18n.language) }))}
          />
        </Form.Item>
        <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, whitespace: true, message: t('common.reasonRequired') }, { max: 2000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="caseRef" label={t('holds.caseRef')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function ReleaseHoldDrawer({ hold, onClose }: { hold: HoldView | null; onClose: () => void }) {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const [form] = Form.useForm<{ reason: string }>();
  const release = useReleaseHold();

  useEffect(() => {
    if (!hold) return;
    form.resetFields();
    release.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [hold, form]);

  const submit = async () => {
    if (!hold) return;
    let v: { reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await release.mutateAsync({ id: hold.id, reason: v.reason.trim() });
      fb.done(t('holds.released'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={hold !== null}
      onClose={onClose}
      title={t('holds.releaseTitle')}
      onSubmit={() => void submit()}
      submitting={release.isPending}
      error={release.error}
      submitLabel={t('holds.release')}
      width={440}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, whitespace: true, message: t('common.reasonRequired') }, { max: 2000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
