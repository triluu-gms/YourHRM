import { useMemo, useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Modal, Select, Space, Tabs, Tag, Tooltip, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, useHasRole, useOperator } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import {
  INITIAL_SEED,
  diffPacks,
  legalReferenceList,
  showValue,
  type DiffLine,
  type LoadReport,
  type OverrideConflict,
  type PackValue,
  type PackView,
  type ParamDefinition,
  type PublishResult,
} from './api';
import {
  useAddValue,
  useApprove,
  useDefinitions,
  useDeleteValue,
  usePack,
  usePacks,
  usePublish,
  useReturnToDraft,
  useSeed,
  useSubmitForTest,
} from './queries';

/**
 * One pack version: the dated values (edited while DRAFT, US-SAAS-031), the lifecycle DRAFT → IN_TEST → APPROVED (by
 * an operator other than the author) → PUBLISHED with the override conflicts the publication reports (US-SAAS-032),
 * the initial VN pack load (US-SAAS-036) and the difference to another version.
 */
export function LegalPackDetailPage({ packId }: { packId: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const q = usePack(packId);
  const [published, setPublished] = useState<PublishResult | null>(null);
  const [seedReport, setSeedReport] = useState<LoadReport | null>(null);
  const pack = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!pack) return <Card loading />;
  return (
    <div>
      <PageHeader
        title={`${pack.packCode} v${pack.version} · ${pack.title}`}
        breadcrumb={[{ label: t('legal.title'), to: '/platform/legal-packs' }, { label: `v${pack.version}` }]}
        extra={<PackActions pack={pack} onPublished={setPublished} onSeeded={setSeedReport} />}
      >
        <StatusTag status={pack.status} labels={labels} />
      </PageHeader>
      {published ? <PublishResultCard result={published} /> : null}
      {seedReport ? <SeedReportCard report={seedReport} /> : null}
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: t('legal.references'), value: legalReferenceList(pack.legalReferences).map((r) => <Tag key={r.doc}>{r.issued ? `${r.doc} (${formatDate(r.issued)})` : r.doc}</Tag>) },
          { label: t('legal.testSuiteRef'), value: pack.testSuiteRef },
          { label: t('legal.publishedAt'), value: pack.publishedAt ? formatDateTime(pack.publishedAt) : null },
          { label: t('legal.contentSha256'), value: pack.contentSha256 ? <Typography.Text code>{pack.contentSha256.slice(0, 16)}</Typography.Text> : null },
        ]}
      />
      <Tabs
        items={[
          { key: 'values', label: t('legal.tabValues', { count: pack.values?.length ?? 0 }), children: <ValuesTab pack={pack} /> },
          { key: 'diff', label: t('legal.tabDiff'), children: <DiffTab pack={pack} /> },
        ]}
      />
    </div>
  );
}

function PackActions({ pack, onPublished, onSeeded }: { pack: PackView; onPublished: (r: PublishResult) => void; onSeeded: (r: LoadReport) => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const operator = useOperator().data;
  const isAuthor = operator?.operatorId === pack.createdBy;
  const toTest = useSubmitForTest(pack.id);
  const back = useReturnToDraft(pack.id);
  const approve = useApprove(pack.id);
  const publish = usePublish(pack.id);
  const seed = useSeed(pack.id);
  const [testOpen, setTestOpen] = useState(false);
  const [suiteRef, setSuiteRef] = useState('');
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
      {pack.status === 'DRAFT' ? (
        <RoleGate anyOf={R.LEGAL_AUTHOR}>
          <ConfirmButton title={t('legal.seedConfirm', { seed: INITIAL_SEED })} loading={seed.isPending} onConfirm={() => run(async () => onSeeded(await seed.mutateAsync(INITIAL_SEED)))}>
            {t('legal.loadInitial')}
          </ConfirmButton>
          <Button type="primary" onClick={() => setTestOpen(true)}>
            {t('legal.submitTest')}
          </Button>
        </RoleGate>
      ) : null}
      {pack.status === 'IN_TEST' || pack.status === 'APPROVED' ? (
        <RoleGate anyOf={[R.LEGAL_AUTHOR, R.LEGAL_APPROVER]}>
          <ConfirmButton title={t('legal.returnConfirm')} loading={back.isPending} onConfirm={() => run(() => back.mutateAsync(undefined))}>
            {t('legal.returnToDraft')}
          </ConfirmButton>
        </RoleGate>
      ) : null}
      {pack.status === 'IN_TEST' ? (
        <RoleGate anyOf={R.LEGAL_APPROVER}>
          <Tooltip title={isAuthor ? t('legal.fourEyes') : undefined}>
            <span>
              <ConfirmButton type="primary" disabled={isAuthor} title={t('legal.approveConfirm')} loading={approve.isPending} onConfirm={() => run(() => approve.mutateAsync(undefined))}>
                {t('legal.approve')}
              </ConfirmButton>
            </span>
          </Tooltip>
        </RoleGate>
      ) : null}
      {pack.status === 'APPROVED' ? (
        <RoleGate anyOf={R.LEGAL_PUBLISHER}>
          <ConfirmButton type="primary" title={t('legal.publishConfirm')} loading={publish.isPending} onConfirm={() => run(async () => onPublished(await publish.mutateAsync()))}>
            {t('legal.publish')}
          </ConfirmButton>
        </RoleGate>
      ) : null}
      <Modal
        open={testOpen}
        title={t('legal.submitTest')}
        okText={t('legal.submitTest')}
        okButtonProps={{ disabled: !suiteRef.trim(), loading: toTest.isPending }}
        onCancel={() => setTestOpen(false)}
        onOk={async () => {
          try {
            await toTest.mutateAsync(suiteRef.trim());
            feedback.done();
            setTestOpen(false);
          } catch {
            // shown in the modal
          }
        }}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">{t('legal.submitTestHint')}</Typography.Paragraph>
        {toTest.error ? <ProblemAlert error={toTest.error} style={{ marginBottom: 12 }} /> : null}
        <Input aria-label={t('legal.testSuiteRef')} placeholder={t('legal.testSuiteRefPlaceholder')} value={suiteRef} onChange={(e) => setSuiteRef(e.target.value)} />
      </Modal>
    </>
  );
}

function PublishResultCard({ result }: { result: PublishResult }) {
  const { t } = useTranslation(CONTENT_NS);
  return (
    <Card size="small" title={t('legal.publishedTitle')} style={{ marginBottom: 16 }}>
      <Typography.Paragraph>
        {t('legal.changedKeys', { count: result.changedKeys.length })}
        {result.effectiveDate ? ` ${t('legal.effectiveFrom', { date: formatDate(result.effectiveDate) })}` : ''}
      </Typography.Paragraph>
      <Space wrap style={{ marginBottom: 12 }}>
        {result.changedKeys.map((k) => (
          <Tag key={k}>{k}</Tag>
        ))}
      </Space>
      {result.overrideConflicts.length === 0 ? (
        <Alert type="success" showIcon message={t('legal.noConflicts')} />
      ) : (
        <>
          <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('legal.conflicts', { count: result.overrideConflicts.length })} description={t('legal.conflictsHint')} />
          <ConflictsTable conflicts={result.overrideConflicts} />
        </>
      )}
    </Card>
  );
}

export function ConflictsTable({ conflicts }: { conflicts: OverrideConflict[] }) {
  const { t } = useTranslation(CONTENT_NS);
  return (
    <DataTable<OverrideConflict>
      rowKey={(c) => `${c.overrideSetId}-${c.key}-${c.validFrom}-${c.violation.statutoryFrom}`}
      data={conflicts}
      columns={[
        { title: t('legal.tenant'), dataIndex: 'tenantId', render: (id: string) => <Typography.Text code>{id.slice(0, 8)}</Typography.Text> },
        { title: t('legal.key'), dataIndex: 'key' },
        { title: t('legal.overrideSet'), dataIndex: 'overrideVersion', render: (v: number) => `v${v}` },
        {
          title: t('legal.scope'),
          key: 'scope',
          render: (_: unknown, c) => t(`legal.level.${c.locationId ? 'LOCATION' : c.legalEntityId ? 'LEGAL_ENTITY' : 'TENANT'}`),
        },
        { title: t('legal.rule.label'), key: 'rule', render: (_: unknown, c) => t(`legal.rule.${c.violation.rule}`) },
        { title: t('legal.statutory'), key: 'statutory', render: (_: unknown, c) => `${formatNumber(c.violation.statutory)} (${formatDate(c.violation.statutoryFrom)})` },
        { title: t('legal.override'), key: 'override', render: (_: unknown, c) => formatNumber(c.violation.override) },
      ]}
    />
  );
}

function SeedReportCard({ report }: { report: LoadReport }) {
  const { t } = useTranslation(CONTENT_NS);
  return (
    <Card size="small" title={t('legal.seedTitle', { seed: report.seed })} style={{ marginBottom: 16 }}>
      <Typography.Paragraph>{t('legal.seedSummary', { values: report.valuesAdded, defined: report.definedKeys.length, existing: report.existingKeys.length })}</Typography.Paragraph>
      {report.conflictingKeys.length ? (
        <Alert type="warning" showIcon style={{ marginBottom: 8 }} message={t('legal.seedConflicting', { keys: report.conflictingKeys.join(', ') })} />
      ) : null}
      {report.skippedValues.length ? <Alert type="info" showIcon message={t('legal.seedSkipped', { values: report.skippedValues.join(', ') })} /> : null}
    </Card>
  );
}

function ValuesTab({ pack }: { pack: PackView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const canEdit = useHasRole(R.LEGAL_AUTHOR) && pack.status === 'DRAFT';
  const del = useDeleteValue(pack.id);
  const [filter, setFilter] = useState('');
  const [open, setOpen] = useState(false);
  const needle = filter.trim().toLowerCase();
  const rows = (pack.values ?? []).filter((v) => !needle || v.key.toLowerCase().includes(needle));
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear aria-label={t('legal.searchKey')} placeholder={t('legal.searchKey')} style={{ width: 280 }} onChange={(e) => setFilter(e.target.value)} />
        {canEdit ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('legal.addValue')}
          </Button>
        ) : null}
      </Space>
      <DataTable<PackValue>
        data={rows}
        columns={[
          { title: t('legal.key'), dataIndex: 'key', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
          { title: t('legal.validFrom'), dataIndex: 'validFrom', render: (d: string) => formatDate(d) },
          { title: t('legal.validTo'), dataIndex: 'validTo', render: (d?: string | null) => (d ? formatDate(d) : t('legal.openEnded')) },
          { title: t('legal.value'), key: 'value', render: (_: unknown, v) => <Typography.Text style={{ maxWidth: 360 }} ellipsis={{ tooltip: showValue(v) }}>{showValue(v)}</Typography.Text> },
          { title: t('legal.legalRef'), dataIndex: 'legalRef' },
          { title: t('legal.note'), dataIndex: 'note', render: (n?: string | null) => n ?? '' },
          ...(canEdit
            ? [
                {
                  title: '',
                  key: 'actions',
                  render: (_: unknown, v: PackValue) => (
                    <ConfirmButton
                      size="small"
                      danger
                      title={t('legal.deleteValueConfirm')}
                      onConfirm={async () => {
                        try {
                          await del.mutateAsync(v.id);
                          feedback.deleted();
                        } catch (e) {
                          feedback.failed(e);
                        }
                      }}
                    >
                      {t('common.delete')}
                    </ConfirmButton>
                  ),
                },
              ]
            : []),
        ]}
      />
      {open ? <ValueDrawer packId={pack.id} onClose={() => setOpen(false)} /> : null}
    </>
  );
}

interface ValueForm {
  key: string;
  validFrom: Dayjs;
  validTo?: Dayjs | null;
  value?: string | boolean | Dayjs;
  legalRef: string;
  note?: string;
}

/** The value in the shape its key's type needs: scalars as typed, structures parsed from JSON. */
export function toWireValue(def: ParamDefinition | undefined, raw: unknown): unknown {
  if (!def) return raw;
  if (def.valueType !== 'SCALAR') return JSON.parse(String(raw)) as unknown;
  if (def.scalarType === 'BOOL') return raw === true || raw === 'true';
  if (def.scalarType === 'DATE') return (raw as Dayjs).format(ISO_DATE);
  if (def.scalarType === 'TEXT') return String(raw);
  return Number(String(raw).replace(/\s/g, ''));
}

function ValueDrawer({ packId, onClose }: { packId: UUID; onClose: () => void }) {
  const { t, i18n } = useTranslation(CONTENT_NS);
  const en = i18n.language.startsWith('en');
  const [form] = Form.useForm<ValueForm>();
  const defs = useDefinitions();
  const add = useAddValue(packId);
  const feedback = useFeedback();
  const key = Form.useWatch('key', form);
  const def = useMemo(() => defs.data?.find((d) => d.key === key), [defs.data, key]);
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await add.mutateAsync({
        key: v.key,
        validFrom: v.validFrom.format(ISO_DATE),
        validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
        value: toWireValue(def, v.value),
        legalRef: v.legalRef,
        note: v.note || null,
      });
      feedback.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  const jsonRule = {
    validator: async (_: unknown, s: string) => {
      try {
        JSON.parse(s);
      } catch {
        throw new Error(t('legal.invalidJson'));
      }
    },
  };
  return (
    <FormDrawer open onClose={onClose} title={t('legal.addValue')} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form form={form} layout="vertical">
        <Form.Item name="key" label={t('legal.key')} rules={[{ required: true }]}>
          <Select
            showSearch
            loading={defs.isLoading}
            optionFilterProp="label"
            options={(defs.data ?? []).map((d) => ({ value: d.key, label: `${d.key} · ${en ? d.descriptionEn : d.descriptionVi}` }))}
          />
        </Form.Item>
        {def ? (
          <Typography.Paragraph type="secondary">
            {t(`legal.valueType.${def.valueType}`)}
            {def.scalarType ? ` · ${t(`legal.scalarType.${def.scalarType}`)}` : ''}
            {def.unit ? ` · ${def.unit}` : ''}
          </Typography.Paragraph>
        ) : null}
        <Space wrap>
          <Form.Item name="validFrom" label={t('legal.validFrom')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item
            name="validTo"
            label={t('legal.validToExclusive')}
            dependencies={['validFrom']}
            rules={[
              ({ getFieldValue }) => ({
                validator: async (_, d?: Dayjs | null) => {
                  const from = getFieldValue('validFrom') as Dayjs | undefined;
                  if (d && from && !d.isAfter(from, 'day')) throw new Error(t('legal.validToAfter'));
                },
              }),
            ]}
          >
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        {!def || def.valueType === 'SCALAR' ? (
          def?.scalarType === 'BOOL' ? (
            <Form.Item name="value" label={t('legal.value')} rules={[{ required: true }]}>
              <Select options={[{ value: true, label: t('legal.true') }, { value: false, label: t('legal.false') }]} />
            </Form.Item>
          ) : def?.scalarType === 'DATE' ? (
            <Form.Item name="value" label={t('legal.value')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          ) : (
            <Form.Item
              name="value"
              label={t('legal.value')}
              rules={[
                { required: true, whitespace: true },
                ...(def && def.scalarType !== 'TEXT'
                  ? [{ validator: async (_: unknown, s: string) => { if (s && Number.isNaN(Number(String(s).replace(/\s/g, '')))) throw new Error(t('legal.invalidNumber')); } }]
                  : []),
              ]}
              extra={def?.scalarType === 'RATE' ? t('legal.rateHint') : undefined}
            >
              <Input />
            </Form.Item>
          )
        ) : (
          <Form.Item name="value" label={t('legal.valueJson')} rules={[{ required: true }, jsonRule]} extra={t('legal.valueJsonHint')}>
            <Input.TextArea rows={6} style={{ fontFamily: 'monospace' }} />
          </Form.Item>
        )}
        <Form.Item name="legalRef" label={t('legal.legalRef')} rules={[{ required: true, whitespace: true }]} extra={t('legal.legalRefHint')}>
          <Input />
        </Form.Item>
        <Form.Item name="note" label={t('legal.note')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function DiffTab({ pack }: { pack: PackView }) {
  const { t } = useTranslation(CONTENT_NS);
  const packs = usePacks();
  const [otherId, setOtherId] = useState<UUID | undefined>(pack.supersedesPackId ?? undefined);
  const other = usePack(otherId);
  const lines = useMemo(() => (other.data ? diffPacks(other.data.values ?? [], pack.values ?? []) : []), [other.data, pack.values]);
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <span>{t('legal.compareWith')}</span>
        <Select
          aria-label={t('legal.compareWith')}
          style={{ width: 320 }}
          value={otherId}
          onChange={setOtherId}
          placeholder={t('legal.choosePack')}
          options={(packs.data ?? []).filter((p) => p.id !== pack.id).map((p) => ({ value: p.id, label: `v${p.version} · ${p.title}` }))}
        />
      </Space>
      {!otherId ? (
        <Alert type="info" showIcon message={t('legal.noBase')} />
      ) : (
        <>
          {other.data ? <Typography.Paragraph type="secondary">{t('legal.diffSummary', { count: lines.length, base: other.data.version })}</Typography.Paragraph> : null}
          <DataTable<DiffLine>
            rowKey={(l) => `${l.kind}-${l.key}-${l.validFrom}`}
            data={lines}
            isLoading={other.isLoading}
            error={other.error}
            columns={[
              {
                title: t('legal.change'),
                dataIndex: 'kind',
                render: (k: string) => <Tag color={k === 'ADDED' ? 'green' : k === 'REMOVED' ? 'red' : 'gold'}>{t(`legal.diff.${k}`)}</Tag>,
              },
              { title: t('legal.key'), dataIndex: 'key', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
              { title: t('legal.validFrom'), dataIndex: 'validFrom', render: (d: string) => formatDate(d) },
              { title: t('legal.before'), key: 'before', render: (_: unknown, l) => showValue(l.before) },
              { title: t('legal.after'), key: 'after', render: (_: unknown, l) => showValue(l.after) },
            ]}
          />
        </>
      )}
    </>
  );
}
