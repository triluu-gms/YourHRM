import { useState } from 'react';
import { Alert, Button, Card, Tabs, Tag, Tooltip, Typography } from 'antd';
import { useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, useOperator } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { legalReferenceList } from '../legal-packs/api';
import { CONTENT_NS } from '../i18n';
import type { TemplateField, TemplatePublishResult, TemplateRow } from './api';
import { useApproveTemplate, useDeleteTemplate, usePublishTemplate, useReturnTemplate, useTemplate, useWithdrawTemplate } from './queries';
import { TemplateDrawer } from './TemplateDrawer';

/** One template version: mapping, XSD and the four-eyes lifecycle DRAFT → APPROVED → PUBLISHED (→ WITHDRAWN). */
export function TemplateDetailPage({ templateId }: { templateId: UUID }) {
  const { t, i18n } = useTranslation(CONTENT_NS);
  const en = i18n.language.startsWith('en');
  const labels = useStatusLabels();
  const q = useTemplate(templateId);
  const [published, setPublished] = useState<TemplatePublishResult | null>(null);
  const tpl = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!tpl) return <Card loading />;
  return (
    <div>
      <PageHeader
        title={`${tpl.formCode} · ${tpl.templateVersion}`}
        subTitle={en ? tpl.titleEn : tpl.titleVi}
        breadcrumb={[{ label: t('tpl.title'), to: '/platform/statutory-templates' }, { label: tpl.formCode }]}
        extra={<TemplateActions tpl={tpl} onPublished={setPublished} />}
      >
        <StatusTag status={tpl.status} labels={labels} />
      </PageHeader>
      {published ? (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('tpl.publishedMessage')}
          description={t('tpl.publishedDetail', { closed: published.closed.length, superseded: published.superseded.length })}
        />
      ) : null}
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: t('tpl.ownerModule'), value: t(`tpl.module.${tpl.ownerModule}`, { defaultValue: tpl.ownerModule }) },
          { label: t('tpl.outputFormat'), value: tpl.outputFormat },
          { label: t('tpl.validity'), value: `${formatDate(tpl.validFrom)} – ${tpl.validTo ? formatDate(tpl.validTo) : t('legal.openEnded')}` },
          { label: t('legal.references'), value: legalReferenceList(tpl.legalReferences).map((r) => <Tag key={r.doc}>{r.doc}</Tag>) },
          { label: t('tpl.createdAt'), value: formatDateTime(tpl.createdAt) },
          { label: t('tpl.approvedAt'), value: tpl.approvedAt ? formatDateTime(tpl.approvedAt) : null },
          { label: t('legal.publishedAt'), value: tpl.publishedAt ? formatDateTime(tpl.publishedAt) : null },
          { label: t('legal.contentSha256'), value: tpl.contentSha256 ? <Typography.Text code>{tpl.contentSha256.slice(0, 16)}</Typography.Text> : null },
        ]}
      />
      <Tabs
        items={[
          {
            key: 'fields',
            label: t('tpl.fieldsCount', { count: tpl.fields.length }),
            children: (
              <DataTable<TemplateField>
                rowKey="key"
                data={tpl.fields}
                columns={[
                  { title: t('tpl.fieldKey'), dataIndex: 'key', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
                  { title: t('tpl.label'), key: 'label', render: (_: unknown, f) => (en ? f.labelEn : f.labelVi) },
                  { title: t('tpl.section'), dataIndex: 'section', render: (s: string) => t(`tpl.sectionValue.${s}`, { defaultValue: s }) },
                  { title: t('tpl.type'), dataIndex: 'type', render: (s: string) => t(`tpl.typeValue.${s}`, { defaultValue: s }) },
                  { title: t('tpl.required'), dataIndex: 'required', render: (r: boolean) => (r ? t('common.yes') : t('common.no')) },
                  { title: t('tpl.maxLength'), dataIndex: 'maxLength', render: (n?: number | null) => n ?? '' },
                  { title: t('tpl.pattern'), dataIndex: 'pattern', render: (p?: string | null) => (p ? <Typography.Text code>{p}</Typography.Text> : '') },
                  { title: t('tpl.target'), dataIndex: 'target', render: (p?: string | null) => p ?? '' },
                ]}
              />
            ),
          },
          ...(tpl.outputFormat === 'XML'
            ? [
                {
                  key: 'xsd',
                  label: t('tpl.xsd'),
                  children: tpl.xsd ? (
                    <pre style={{ maxHeight: 420, overflow: 'auto', background: '#fafafa', padding: 12 }}>{tpl.xsd}</pre>
                  ) : (
                    <Alert type="warning" showIcon message={t('tpl.xsdMissing')} />
                  ),
                },
              ]
            : []),
        ]}
      />
    </div>
  );
}

function TemplateActions({ tpl, onPublished }: { tpl: TemplateRow; onPublished: (r: TemplatePublishResult) => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const navigate = useNavigate();
  const operator = useOperator().data;
  const isAuthor = operator?.operatorId === tpl.createdBy;
  const approve = useApproveTemplate(tpl.id);
  const back = useReturnTemplate(tpl.id);
  const publish = usePublishTemplate(tpl.id);
  const withdraw = useWithdrawTemplate(tpl.id);
  const del = useDeleteTemplate();
  const [editing, setEditing] = useState(false);
  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      feedback.done();
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <>
      {tpl.status === 'DRAFT' ? (
        <>
          <RoleGate anyOf={R.LEGAL_AUTHOR}>
            <Button onClick={() => setEditing(true)}>{t('common.edit')}</Button>
            <ConfirmButton
              danger
              title={t('tpl.deleteConfirm')}
              loading={del.isPending}
              onConfirm={() =>
                run(async () => {
                  await del.mutateAsync(tpl.id);
                  void navigate({ to: '/platform/statutory-templates' });
                })
              }
            >
              {t('common.delete')}
            </ConfirmButton>
          </RoleGate>
          <RoleGate anyOf={R.LEGAL_APPROVER}>
            <Tooltip title={isAuthor ? t('tpl.fourEyes') : undefined}>
              <span>
                <ConfirmButton type="primary" disabled={isAuthor} title={t('tpl.approveConfirm')} loading={approve.isPending} onConfirm={() => run(() => approve.mutateAsync(undefined))}>
                  {t('legal.approve')}
                </ConfirmButton>
              </span>
            </Tooltip>
          </RoleGate>
        </>
      ) : null}
      {tpl.status === 'APPROVED' ? (
        <>
          <RoleGate anyOf={[R.LEGAL_AUTHOR, R.LEGAL_APPROVER]}>
            <ConfirmButton title={t('legal.returnConfirm')} loading={back.isPending} onConfirm={() => run(() => back.mutateAsync(undefined))}>
              {t('legal.returnToDraft')}
            </ConfirmButton>
          </RoleGate>
          <RoleGate anyOf={R.LEGAL_PUBLISHER}>
            <ConfirmButton type="primary" title={t('tpl.publishConfirm')} loading={publish.isPending} onConfirm={() => run(async () => onPublished(await publish.mutateAsync()))}>
              {t('legal.publish')}
            </ConfirmButton>
          </RoleGate>
        </>
      ) : null}
      {tpl.status === 'PUBLISHED' || tpl.status === 'SUPERSEDED' ? (
        <RoleGate anyOf={R.LEGAL_PUBLISHER}>
          <ConfirmButton danger title={t('tpl.withdrawConfirm')} loading={withdraw.isPending} onConfirm={() => run(() => withdraw.mutateAsync(undefined))}>
            {t('tpl.withdraw')}
          </ConfirmButton>
        </RoleGate>
      ) : null}
      {editing ? <TemplateDrawer template={tpl} onClose={() => setEditing(false)} /> : null}
    </>
  );
}
