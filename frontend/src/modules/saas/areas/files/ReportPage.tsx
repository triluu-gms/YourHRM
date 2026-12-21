import { useMemo, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Radio, Select, Space, Spin, Tag, Typography } from 'antd';
import { CloudUploadOutlined, DownloadOutlined, EyeOutlined, ScheduleOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime } from '@/shared/format';
import { toUiLanguage } from '@/shared/i18n';
import { SaasPermissions as P } from '../../permissions';
import { PREVIEW_LIMIT, type ExportFormat, type ExportLang, type ExportRequest, type ParameterValues, type Preview, type ReportColumn, type ReportParameter } from './api';
import { LegalEntityPicker, PreviewCell, useBilingual, useModuleName } from './common';
import { useExportReport, usePreview, useQueueExport, useReportForm } from './queries';
import { ScheduleDrawer, type ScheduleSeed } from './ReportSchedulesPage';
import { FILES_NS } from './i18n';

type FieldValue = string | number | boolean | Dayjs | null | undefined;

/** The form's initial value of a parameter from its `defaultValue` (request syntax). */
export function initialValue(p: ReportParameter): FieldValue {
  const v = p.defaultValue;
  if (v == null || v === '') return undefined;
  switch (p.type) {
    case 'DATE':
      return dayjs(v);
    case 'MONTH':
      return dayjs(v.length === 7 ? `${v}-01` : v);
    case 'INTEGER':
      return Number(v);
    case 'BOOLEAN':
      return v === 'true';
    default:
      return v;
  }
}

/** Form values → request values (`ISO date`, `yyyy-MM` for a month); empty values are left out. */
export function toParameters(parameters: ReportParameter[], values: Record<string, FieldValue>): ParameterValues {
  const out: ParameterValues = {};
  for (const p of parameters) {
    const v = values[p.name];
    if (v === undefined || v === null || v === '') continue;
    if (dayjs.isDayjs(v)) out[p.name] = p.type === 'MONTH' ? v.format('YYYY-MM') : v.format('YYYY-MM-DD');
    else if (typeof v === 'string') {
      if (v.trim()) out[p.name] = v.trim();
    } else out[p.name] = v;
  }
  return out;
}

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * One report (US-SAAS-046..048): the parameter form from the typed parameters, a masked preview and the export —
 * immediate, or in the background (BR-SAAS-053: large results, offered when the immediate export is too large), or on a
 * schedule (BR-SAAS-048) with the parameters in use.
 */
export function ReportPage({ code }: { code: string }) {
  const { t, i18n } = useTranslation(FILES_NS);
  const { t: tc } = useTranslation();
  const pick = useBilingual();
  const moduleName = useModuleName();
  const fb = useFeedback();
  const q = useReportForm(code);
  const preview = usePreview(code);
  const exporter = useExportReport(code);
  const queue = useQueueExport(code, q.data?.report.kind ?? 'REPORT');
  const [scheduling, setScheduling] = useState<ScheduleSeed | null>(null);
  const [form] = Form.useForm<Record<string, FieldValue>>();
  const [format, setFormat] = useState<ExportFormat>('xlsx');
  const [lang, setLang] = useState<ExportLang>(toUiLanguage(i18n.language));
  const [columns, setColumns] = useState<string[] | null>(null);

  const initial = useMemo(() => Object.fromEntries((q.data?.parameters ?? []).map((p) => [p.name, initialValue(p)])), [q.data]);

  if (q.isLoading) return <Spin />;
  if (!q.data) return <ProblemAlert error={q.error} />;
  const { report, parameters, columns: allColumns, canExport } = q.data;
  const chosen = columns ?? allColumns.map((c) => c.key);

  const values = async (): Promise<ParameterValues | null> => {
    try {
      return toParameters(parameters, await form.validateFields());
    } catch {
      return null;
    }
  };

  const runPreview = async () => {
    const p = await values();
    if (p) preview.mutate({ parameters: p, limit: PREVIEW_LIMIT });
  };

  const request = (p: ParameterValues): ExportRequest => ({ parameters: p, format, lang, columns: chosen.length === allColumns.length ? [] : orderBy(allColumns, chosen) });

  const runExport = async () => {
    const p = await values();
    if (!p) return;
    queue.reset();
    try {
      const name = await exporter.mutateAsync(request(p));
      fb.done(t('report.exported', { fileName: name }));
    } catch {
      // shown in the export card
    }
  };

  const runInBackground = async () => {
    const p = await values();
    if (!p) return;
    exporter.reset();
    try {
      await queue.mutateAsync(request(p));
      fb.done(t('report.queued'));
    } catch {
      // shown in the export card
    }
  };

  const openSchedule = async () => {
    const p = await values();
    if (!p) return;
    const r = request(p);
    setScheduling({ reportCode: code, reportName: pick(report.nameVi, report.nameEn, report.code), parameters: r.parameters, columns: r.columns, format, lang });
  };

  return (
    <div>
      <PageHeader
        title={pick(report.nameVi, report.nameEn, report.code)}
        subTitle={pick(report.descriptionVi, report.descriptionEn) || undefined}
        breadcrumb={[{ label: t('catalogue.title'), to: '/saas/reports' }, { label: pick(report.nameVi, report.nameEn, report.code) }]}
        extra={
          <>
            <Tag>{moduleName(report.module)}</Tag>
            <Tag color={report.kind === 'LIST' ? 'blue' : 'purple'}>{t(`kind.${report.kind}`, { defaultValue: report.kind })}</Tag>
          </>
        }
      />

      <Card size="small" title={t('report.parameters')}>
        {parameters.length === 0 ? <Typography.Paragraph type="secondary">{t('report.noParameters')}</Typography.Paragraph> : null}
        <Form form={form} layout="vertical" initialValues={initial} style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(240px, 1fr))', columnGap: 16 }}>
          {parameters.map((p) => (
            <Form.Item
              key={p.name}
              name={p.name}
              label={pick(p.labelVi, p.labelEn, p.name)}
              valuePropName="value"
              rules={[
                { required: p.required, message: t('report.required') },
                ...(p.type === 'UUID' && p.name !== 'legalEntityId' ? [{ pattern: UUID_PATTERN, message: t('report.invalidUuid') }] : []),
              ]}
            >
              <ParameterInput parameter={p} label={pick(p.labelVi, p.labelEn, p.name)} />
            </Form.Item>
          ))}
        </Form>
        <Button type="primary" icon={<EyeOutlined />} loading={preview.isPending} onClick={runPreview}>
          {t('report.preview')}
        </Button>
      </Card>

      {preview.error ? <ProblemAlert error={preview.error} style={{ marginTop: 16 }} /> : null}
      {preview.data ? <PreviewTable preview={preview.data} /> : null}

      <PermissionGate anyOf={P.REPORT_EXPORT}>
        <Card size="small" title={t('report.export')} style={{ marginTop: 16 }}>
          {!canExport ? (
            <Alert type="info" showIcon message={t('report.cannotExport')} />
          ) : (
            <Space direction="vertical" size="middle" style={{ width: '100%' }}>
              <div>
                <Typography.Text strong>{t('report.columns')}</Typography.Text>
                <div>
                  <Checkbox.Group
                    value={chosen}
                    onChange={(v) => setColumns(v as string[])}
                    options={allColumns.map((c) => ({
                      value: c.key,
                      label: (
                        <span>
                          {pick(c.labelVi, c.labelEn, c.key)} {c.sensitivity !== 'NONE' ? <Tag color="orange">{t(`sensitivity.${c.sensitivity}`)}</Tag> : null}
                        </span>
                      ),
                    }))}
                  />
                </div>
              </div>
              <Space wrap size="large">
                <div>
                  <Typography.Text strong id="report-format">
                    {t('report.format')}
                  </Typography.Text>
                  <div>
                    <Radio.Group aria-labelledby="report-format" value={format} onChange={(e) => setFormat(e.target.value as ExportFormat)}>
                      <Radio value="xlsx">{t('format.xlsx')}</Radio>
                      <Radio value="csv">{t('format.csv')}</Radio>
                      <Radio value="pdf">{t('format.pdf')}</Radio>
                    </Radio.Group>
                  </div>
                </div>
                <div>
                  <Typography.Text strong id="report-lang">
                    {t('report.language')}
                  </Typography.Text>
                  <div>
                    <Radio.Group aria-labelledby="report-lang" value={lang} onChange={(e) => setLang(e.target.value as ExportLang)}>
                      <Radio value="vi">{tc('common.vietnamese')}</Radio>
                      <Radio value="en">{tc('common.english')}</Radio>
                    </Radio.Group>
                  </div>
                </div>
              </Space>
              <Typography.Text type="secondary">{t('report.exportHint')}</Typography.Text>
              <Space wrap>
                <Button type="primary" icon={<DownloadOutlined />} loading={exporter.isPending} disabled={chosen.length === 0} onClick={runExport}>
                  {t('report.exportButton')}
                </Button>
                <Button icon={<CloudUploadOutlined />} loading={queue.isPending} disabled={chosen.length === 0} onClick={() => void runInBackground()}>
                  {t('report.backgroundButton')}
                </Button>
                <PermissionGate anyOf={P.REPORT_SCHEDULE_UPDATE}>
                  <Button icon={<ScheduleOutlined />} disabled={chosen.length === 0} onClick={() => void openSchedule()}>
                    {t('report.scheduleButton')}
                  </Button>
                </PermissionGate>
              </Space>
              {exporter.error ? <ExportProblem error={exporter.error} format={format} onBackground={() => void runInBackground()} /> : null}
              {queue.error ? <ProblemAlert error={queue.error} /> : null}
              {queue.data ? (
                <Alert
                  type="success"
                  showIcon
                  message={t('report.queuedTitle')}
                  description={
                    <span>
                      {t('report.queuedHint')} <Link to="/saas/report-exports">{t('exports.title')}</Link>
                    </span>
                  }
                />
              ) : null}
            </Space>
          )}
        </Card>
      </PermissionGate>
      {scheduling ? <ScheduleDrawer seed={scheduling} onClose={() => setScheduling(null)} /> : null}
    </div>
  );
}

/** Keeps the catalogue's column order for the chosen keys. */
const orderBy = (all: ReportColumn[], chosen: string[]) => all.map((c) => c.key).filter((k) => chosen.includes(k));

function ParameterInput({
  parameter: p,
  label,
  value,
  onChange,
}: {
  parameter: ReportParameter;
  label: string;
  value?: FieldValue;
  onChange?: (v: FieldValue) => void;
}) {
  const { t } = useTranslation();
  const common = { 'aria-label': label, style: { width: '100%' } };
  switch (p.type) {
    case 'DATE':
      return <DatePicker {...common} format={DATE_FORMAT} value={(value as Dayjs | null) ?? null} onChange={(d) => onChange?.(d)} />;
    case 'MONTH':
      return <DatePicker {...common} picker="month" format="MM/YYYY" value={(value as Dayjs | null) ?? null} onChange={(d) => onChange?.(d)} />;
    case 'INTEGER':
      return <InputNumber {...common} precision={0} value={value as number | null} onChange={(v) => onChange?.(v)} />;
    case 'BOOLEAN':
      return (
        <Select<string>
          {...common}
          allowClear={!p.required}
          value={typeof value === 'boolean' ? String(value) : undefined}
          onChange={(v) => onChange?.(v === undefined ? undefined : v === 'true')}
          options={[
            { value: 'true', label: t('common.yes') },
            { value: 'false', label: t('common.no') },
          ]}
        />
      );
    case 'ENUM':
      return (
        <Select<string>
          {...common}
          allowClear={!p.required}
          value={value as string | undefined}
          onChange={(v) => onChange?.(v)}
          options={p.options.map((o) => ({ value: o, label: t(`status.${o}`, { defaultValue: o }) }))}
        />
      );
    case 'UUID':
      if (p.name === 'legalEntityId') {
        return <LegalEntityPicker {...common} value={value as string | undefined} onChange={(v) => onChange?.(v)} />;
      }
      return <Input {...common} allowClear value={value as string | undefined} onChange={(e) => onChange?.(e.target.value)} />;
    default:
      return <Input {...common} allowClear value={value as string | undefined} onChange={(e) => onChange?.(e.target.value)} />;
  }
}

/** The preview: masked cells shown masked, the as-of time and a notice when only the first rows are shown. */
function PreviewTable({ preview }: { preview: Preview }) {
  const { t } = useTranslation(FILES_NS);
  const pick = useBilingual();
  const rows = preview.rows.map((cells, i) => ({ __row: i, cells }));
  return (
    <Card size="small" title={t('report.previewTitle')} style={{ marginTop: 16 }}>
      <Space wrap style={{ marginBottom: 12 }}>
        <Tag color="blue">{t('report.dataAsOf', { at: formatDateTime(preview.dataAsOf) })}</Tag>
        {preview.asOf ? <Tag color="blue">{t('report.asOf', { date: formatDate(preview.asOf) })}</Tag> : null}
        <Tag color={preview.maskLevel === 'NONE' ? 'default' : 'orange'}>{t(`maskLevel.${preview.maskLevel}`, { defaultValue: preview.maskLevel })}</Tag>
        <Typography.Text type="secondary">{t('report.rowsShown', { count: preview.rows.length })}</Typography.Text>
      </Space>
      {preview.truncated ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('report.truncated', { count: preview.rows.length })} /> : null}
      <DataTable<{ __row: number; cells: string[] }>
        rowKey="__row"
        data={rows}
        columns={preview.columns.map((c, i) => ({
          key: c.key,
          title: pick(c.labelVi, c.labelEn, c.key),
          align: c.type === 'MONEY' || c.type === 'INTEGER' || c.type === 'DECIMAL' ? ('right' as const) : undefined,
          render: (_: unknown, r: { cells: string[] }) => <PreviewCell value={r.cells[i]} />,
        }))}
      />
    </Card>
  );
}

/** 422 `export-too-large` names the row limit: say it, and suggest narrowing (or CSV / xlsx when PDF). */
function ExportProblem({ error, format, onBackground }: { error: unknown; format: ExportFormat; onBackground: () => void }) {
  const { t } = useTranslation(FILES_NS);
  if (error instanceof ApiProblem && error.code === 'export-too-large') {
    const limit = typeof error.problem.limit === 'number' ? error.problem.limit : undefined;
    const background = error.problem.background === true;
    return (
      <Alert
        type="warning"
        showIcon
        message={t('report.tooLarge', { limit: limit ?? '?' })}
        description={format === 'pdf' ? t('report.tooLargePdf') : background ? t('report.tooLargeBackground') : t('report.tooLargeHint')}
        action={
          background ? (
            <Button size="small" type="primary" onClick={onBackground}>
              {t('report.backgroundButton')}
            </Button>
          ) : undefined
        }
      />
    );
  }
  return <ProblemAlert error={error} />;
}
