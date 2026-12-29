import { useEffect, useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Tabs, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { FilePickButton } from '../compliance/evidence';
import { PersonLink } from '../compliance/PersonLink';
import {
  CONFIDENTIALITIES,
  CORE_TEMPLATE_MANAGE,
  RETENTION_ANCHORS,
  type CategoryRequest,
  type CategoryView,
  type ChainCheck,
  type PersonCandidate,
  type PurgeCandidate,
  type PurgeEntry,
  type TemplateDefinition,
  type TemplateView,
} from './api';
import { categoryName } from './EmployeeDocumentsTab';
import {
  useCategories,
  useCreateTemplate,
  useDocumentsDue,
  usePersonsDue,
  usePublishTemplateVersion,
  usePurgeDocuments,
  usePurgeLog,
  usePurgePersons,
  useSaveCategory,
  useTemplates,
  useUploadTemplateVersion,
  useVerifyLog,
} from './queries';
import './i18n';

// ------------------------------------------------------------------------------------------- categories

/** Document categories with retention, confidentiality and ESS visibility (BR-PPL-133, NFR-PPL-012). */
export function DocumentCategoriesPage() {
  const { t } = useTranslation('people-documents');
  const { t: tc } = useTranslation();
  const query = useCategories();
  const canManage = usePermission(P.DOCUMENT_CATEGORY_MANAGE);
  const [editing, setEditing] = useState<CategoryView | 'new' | null>(null);
  const yn = (v: boolean) => (v ? t('common.yes') : t('common.no'));

  return (
    <div>
      <PageHeader title={t('categories.title')} subTitle={t('categories.intro')}>
        {canManage ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {t('categories.add')}
          </Button>
        ) : null}
      </PageHeader>
      <DataTable<CategoryView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('categories.code'), dataIndex: 'code' },
          { title: t('categories.nameVi'), dataIndex: 'nameVi' },
          { title: t('categories.nameEn'), dataIndex: 'nameEn', render: (v: string | null) => v ?? '—' },
          { title: t('categories.retentionYears'), dataIndex: 'retentionYears', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: t('categories.effectiveYears'),
            dataIndex: 'effectiveRetentionYears',
            align: 'right',
            render: (v: number | null) => (v == null ? t('common.forever') : v),
          },
          { title: t('categories.anchor'), dataIndex: 'retentionAnchor', render: (v: string) => t(`anchor.${v}`, { defaultValue: v }) },
          { title: t('categories.statutory'), dataIndex: 'statutory', render: yn },
          {
            title: t('categories.confidentiality'),
            dataIndex: 'confidentiality',
            render: (c: string) => <Tag color={c === 'RESTRICTED' ? 'red' : undefined}>{t(`confidentiality.${c}`, { defaultValue: c })}</Tag>,
          },
          { title: t('categories.essVisible'), dataIndex: 'essVisible', render: yn },
          { title: t('categories.active'), dataIndex: 'active', render: yn },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_, c) =>
              canManage ? (
                <Button type="link" size="small" onClick={() => setEditing(c)}>
                  {tc('action.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <CategoryDrawer editing={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

type CategoryValues = CategoryRequest & { code: string };

function CategoryDrawer({ editing, onClose }: { editing: CategoryView | 'new' | null; onClose: () => void }) {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const [form] = Form.useForm<CategoryValues>();
  const save = useSaveCategory();
  const existing = editing && editing !== 'new' ? editing : null;

  useEffect(() => {
    if (!editing) return;
    form.resetFields();
    save.reset();
    form.setFieldsValue(
      existing
        ? { ...existing, nameEn: existing.nameEn ?? undefined, retentionClassCode: existing.retentionClassCode ?? undefined }
        : { retentionAnchor: 'EMPLOYMENT_END', confidentiality: 'CONFIDENTIAL', statutory: false, essVisible: false, active: true, retentionYears: 5 },
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [editing, form]);

  const submit = async () => {
    let v: CategoryValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const { code, ...rest } = v;
    try {
      await save.mutateAsync({
        code: existing?.code ?? code.trim().toUpperCase(),
        body: {
          ...rest,
          nameEn: rest.nameEn?.trim() || null,
          retentionClassCode: rest.retentionClassCode?.trim() || null,
          retentionYears: rest.retentionYears ?? null,
          statutory: !!rest.statutory,
          essVisible: !!rest.essVisible,
          active: !!rest.active,
          version: existing?.version ?? null,
        },
      });
      fb.saved(t('categories.saved'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open={editing !== null}
      onClose={onClose}
      title={existing ? t('categories.edit') : t('categories.add')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={520}
    >
      <Form form={form} layout="vertical">
        <Form.Item
          name="code"
          label={t('categories.code')}
          rules={existing ? [] : [{ required: true, pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/, message: t('categories.codeRequired') }]}
        >
          <Input disabled={!!existing} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('categories.nameVi')} rules={[{ required: true, whitespace: true, message: t('categories.nameRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('categories.nameEn')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Space size="large" wrap>
          <Form.Item name="retentionYears" label={t('categories.retentionYears')}>
            <InputNumber min={0} max={100} precision={0} />
          </Form.Item>
          <Form.Item name="retentionAnchor" label={t('categories.anchor')} rules={[{ required: true }]}>
            <Select style={{ width: 200 }} options={RETENTION_ANCHORS.map((v) => ({ value: v, label: t(`anchor.${v}`) }))} />
          </Form.Item>
        </Space>
        <Form.Item name="confidentiality" label={t('categories.confidentiality')} rules={[{ required: true }]}>
          <Select options={CONFIDENTIALITIES.map((v) => ({ value: v, label: t(`confidentiality.${v}`) }))} />
        </Form.Item>
        <Form.Item name="statutory" valuePropName="checked">
          <Checkbox>{t('categories.statutory')}</Checkbox>
        </Form.Item>
        <Form.Item name="essVisible" valuePropName="checked">
          <Checkbox>{t('categories.essVisible')}</Checkbox>
        </Form.Item>
        <Form.Item name="active" valuePropName="checked">
          <Checkbox>{t('categories.active')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------- retention

/** Retention review and purge (BR-PPL-154, NFR-PPL-012): due documents, due persons, tamper-evident log. */
export function RetentionPage() {
  const { t, i18n } = useTranslation('people-documents');
  const fb = useFeedback();
  const categories = useCategories();
  const docs = useDocumentsDue();
  const persons = usePersonsDue();
  const log = usePurgeLog();
  const purgeDocs = usePurgeDocuments();
  const purgePersons = usePurgePersons();
  const verify = useVerifyLog();
  const [check, setCheck] = useState<ChainCheck | null>(null);

  const heldTag = (held: boolean) => (held ? <Tag color="purple">{t('repository.held')}</Tag> : null);

  return (
    <div>
      <PageHeader title={t('retention.title')} subTitle={t('retention.intro')} />
      <Tabs
        items={[
          {
            key: 'documents',
            label: `${t('retention.documentsTab')} (${docs.data?.length ?? 0})`,
            children: (
              <>
                <div style={{ textAlign: 'right', marginBottom: 12 }}>
                  <ConfirmButton
                    danger
                    disabled={!docs.data?.some((d) => !d.held)}
                    title={t('retention.purgeDocumentsConfirm')}
                    onConfirm={async () => {
                      try {
                        const r = await purgeDocs.mutateAsync(undefined);
                        fb.done(t('retention.purgedDocuments', { purged: r.purged, heldBack: r.heldBack }));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('retention.purgeDocuments')}
                  </ConfirmButton>
                </div>
                <DataTable<PurgeCandidate>
                  rowKey="hrDocumentId"
                  data={docs.data}
                  isLoading={docs.isLoading}
                  error={docs.error}
                  locale={{ emptyText: t('retention.empty') }}
                  columns={[
                    { title: t('common.person'), dataIndex: 'personId', render: (id: UUID) => <PersonLink personId={id} /> },
                    { title: t('common.category'), dataIndex: 'categoryCode', render: (c: string) => categoryName(categories.data, c, i18n.language) },
                    { title: t('repository.retentionUntil'), dataIndex: 'retentionUntil', render: (v: string) => formatDate(v) },
                    { key: 'held', render: (_, d) => heldTag(d.held) },
                  ]}
                />
              </>
            ),
          },
          {
            key: 'persons',
            label: `${t('retention.personsTab')} (${persons.data?.length ?? 0})`,
            children: (
              <>
                <div style={{ textAlign: 'right', marginBottom: 12 }}>
                  <ConfirmButton
                    danger
                    disabled={!persons.data?.some((d) => !d.held)}
                    title={t('retention.purgePersonsConfirm')}
                    onConfirm={async () => {
                      try {
                        const r = await purgePersons.mutateAsync(undefined);
                        fb.done(t('retention.purgedPersons', { restricted: r.restricted, full: r.full, heldBack: r.heldBack }));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('retention.purgePersons')}
                  </ConfirmButton>
                </div>
                <DataTable<PersonCandidate>
                  rowKey={(c) => `${c.personId}:${c.stage}`}
                  data={persons.data}
                  isLoading={persons.isLoading}
                  error={persons.error}
                  locale={{ emptyText: t('retention.empty') }}
                  columns={[
                    { title: t('common.person'), dataIndex: 'personId', render: (id: UUID, c) => <PersonLink personId={id} name={c.employeeNos} /> },
                    { title: t('retention.lastEmploymentEnd'), dataIndex: 'lastEmploymentEnd', render: (v: string) => formatDate(v) },
                    { title: t('retention.stage'), dataIndex: 'stage', render: (s: string) => t(`retention.stages.${s}`, { defaultValue: s }) },
                    { title: t('retention.dueOn'), dataIndex: 'dueOn', render: (v: string) => formatDate(v) },
                    { key: 'held', render: (_, d) => heldTag(d.held) },
                  ]}
                />
              </>
            ),
          },
          {
            key: 'log',
            label: t('retention.logTab'),
            children: (
              <>
                <Space style={{ marginBottom: 12 }}>
                  <Button
                    loading={verify.isPending}
                    onClick={async () => {
                      try {
                        setCheck(await verify.mutateAsync());
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('retention.verify')}
                  </Button>
                  {check ? (
                    <Alert
                      type={check.valid ? 'success' : 'error'}
                      showIcon
                      message={check.valid ? t('retention.verifyOk', { entries: check.entries }) : t('retention.verifyBroken', { entry: check.firstBrokenSeq ?? 0 })}
                    />
                  ) : null}
                </Space>
                <DataTable<PurgeEntry>
                  rowKey="seq"
                  data={log.data}
                  isLoading={log.isLoading}
                  error={log.error}
                  columns={[
                    { title: t('retention.seq'), dataIndex: 'seq', align: 'right' },
                    { title: t('retention.purgedAt'), dataIndex: 'purgedAt', render: (v: string) => formatDateTime(v) },
                    { title: t('common.person'), dataIndex: 'personId', render: (id: UUID) => <PersonLink personId={id} /> },
                    {
                      title: t('retention.target'),
                      key: 'target',
                      render: (_, e) => (e.categoryCode ? categoryName(categories.data, e.categoryCode, i18n.language) : e.target),
                    },
                    { title: t('retention.outcome'), dataIndex: 'outcome', render: (v: string) => t(`retention.outcomes.${v}`, { defaultValue: v }) },
                    { title: t('retention.runRef'), dataIndex: 'runRef' },
                  ]}
                />
              </>
            ),
          },
        ]}
      />
    </div>
  );
}

// ------------------------------------------------------------------------------------------- templates (BR-PPL-131)

interface TemplateRow {
  definition: TemplateDefinition;
  template?: TemplateView;
}

/**
 * People's view of its Core document templates (BR-PPL-131): one row per People template definition with its
 * tenant versions; set up, upload a draft version and publish it through Core's API.
 */
export function HrTemplatesPage() {
  const { t, i18n } = useTranslation('people-documents');
  const fb = useFeedback();
  const query = useTemplates();
  const canManage = usePermission(CORE_TEMPLATE_MANAGE);
  const create = useCreateTemplate();
  const upload = useUploadTemplateVersion();
  const publish = usePublishTemplateVersion();
  const [validFrom, setValidFrom] = useState<string | null>(null);
  const today = dayjs().format('YYYY-MM-DD');

  const rows: TemplateRow[] = (query.data?.definitions ?? []).map((d) => ({
    definition: d,
    template: query.data?.templates.find((x) => x.code === d.code && !x.legalEntityId) ?? query.data?.templates.find((x) => x.code === d.code),
  }));

  const run = async (fn: () => Promise<unknown>, done: string) => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('templates.title')} subTitle={t('templates.intro')}>
        <Space>
          {canManage ? (
            <DatePicker
              aria-label={t('templates.validFrom')}
              placeholder={t('templates.validFrom')}
              onChange={(d) => setValidFrom(toIsoDate(d))}
            />
          ) : null}
          <Link to="/core/document-templates">{t('templates.openCore')}</Link>
        </Space>
      </PageHeader>
      <DataTable<TemplateRow>
        rowKey={(r) => r.definition.code}
        data={rows}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('templates.code'), key: 'code', render: (_, r) => r.definition.code },
          {
            title: t('templates.name'),
            key: 'name',
            render: (_, r) => (i18n.language === 'en' && r.definition.nameEn ? r.definition.nameEn : r.definition.nameVi),
          },
          { title: t('templates.purpose'), key: 'purpose', render: (_, r) => r.definition.purpose },
          {
            title: t('templates.current'),
            key: 'current',
            render: (_, r) => {
              const v = r.template?.versions.find((x) => x.status === 'PUBLISHED' && x.validFrom <= today && (!x.validTo || x.validTo >= today));
              return v ? `v${v.versionNo} (${formatDate(v.validFrom)})` : r.template ? t('templates.none') : <Tag>{t('templates.notCreated')}</Tag>;
            },
          },
          {
            title: t('templates.versions'),
            key: 'versions',
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                {(r.template?.versions ?? []).map((v) => (
                  <Space key={v.id} size={4}>
                    <Typography.Text>
                      v{v.versionNo} · {formatDate(v.validFrom)} · {v.sourceFormat}→{v.outputFormat}
                    </Typography.Text>
                    <StatusTag status={v.status} />
                    {canManage && v.status === 'DRAFT' && r.template ? (
                      <ConfirmButton
                        type="link"
                        size="small"
                        title={t('templates.publishConfirm', { no: v.versionNo })}
                        onConfirm={() => run(() => publish.mutateAsync({ templateId: r.template!.id, versionId: v.id }), t('templates.published'))}
                      >
                        {t('templates.publish')}
                      </ConfirmButton>
                    ) : null}
                  </Space>
                ))}
              </Space>
            ),
          },
          {
            key: 'actions',
            render: (_, r) =>
              !canManage ? null : r.template ? (
                <FilePickButton
                  size="small"
                  accept=".html,.htm,.docx"
                  onFile={(file) => void run(() => upload.mutateAsync({ templateId: r.template!.id, file, validFrom }), t('templates.uploaded'))}
                >
                  {t('templates.upload')}
                </FilePickButton>
              ) : (
                <Button size="small" onClick={() => void run(() => create.mutateAsync(r.definition.code), t('templates.created'))}>
                  {t('templates.create')}
                </Button>
              ),
          },
        ]}
      />
    </div>
  );
}
