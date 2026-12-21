import { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Select, Space, Switch, Table, Tabs, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import dayjs, { type Dayjs } from 'dayjs';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import {
  AGGREGATES,
  OPERATORS,
  VISUALIZATIONS,
  analyticsApi,
  type DatasetColumn,
  type Filter,
  type Measure,
  type Rendered,
  type Spec,
  type Visualization,
} from './api';
import {
  useAudienceRoles,
  useCreateDashboard,
  useCreateDesign,
  useDashboards,
  useDataset,
  useDatasets,
  useDeleteDesign,
  useDesigns,
  useHrMetrics,
  useRenderDashboard,
} from './queries';
import { ANALYTICS_NS } from './i18n';

const MASKED = '••••';

/** Column header: a dataset column's label, or "Sum Amount" for the measure key `SUM(amount)`. */
function useHeader(columns: DatasetColumn[] | undefined) {
  const { t, i18n } = useTranslation(ANALYTICS_NS);
  return (key: string) => {
    const label = (k: string) => {
      const c = columns?.find((x) => x.key === k);
      return c ? (i18n.language === 'vi' ? c.labelVi : c.labelEn) : k;
    };
    const m = /^([A-Z]+)(?:\((.+)\))?$/.exec(key);
    const fn = m?.[1];
    if (m && fn && (AGGREGATES as readonly string[]).includes(fn)) {
      const agg = t(`aggregates.${fn}`);
      return m[2] ? `${agg} ${label(m[2])}` : agg;
    }
    return label(key);
  };
}

/** A result as a table, or as simple bars (first column = category, last column = value) for the chart types. */
export function ResultView({ result, visualization, columns }: { result: Rendered; visualization?: Visualization | null; columns?: DatasetColumn[] }) {
  const { t } = useTranslation(ANALYTICS_NS);
  const header = useHeader(columns);
  const chart = visualization && visualization !== 'TABLE' && visualization !== 'PIVOT' && result.columns.length >= 2;
  const values = result.rows.map((r) => Number(r[r.length - 1]));
  const max = Math.max(1, ...values.filter((v) => Number.isFinite(v)));
  return (
    <div>
      {result.datasetTruncated && <Alert type="warning" showIcon style={{ marginBottom: 8 }} message={t('datasetTruncated')} />}
      {result.truncated && <Alert type="info" showIcon style={{ marginBottom: 8 }} message={t('truncated')} />}
      {result.rows.length === 0 ? (
        <Typography.Text type="secondary">{t('noRows')}</Typography.Text>
      ) : chart ? (
        <div role="list" aria-label={t(`visualizations.${visualization}`)}>
          {result.rows.map((r, i) => {
            const v = values[i] ?? Number.NaN;
            const masked = r[r.length - 1] === MASKED;
            return (
              <div role="listitem" key={i} style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 4 }}>
                <span style={{ width: 160, overflow: 'hidden', textOverflow: 'ellipsis' }}>{String(r[0] ?? '—')}</span>
                <span
                  style={{
                    display: 'inline-block',
                    height: 14,
                    background: '#1677ff',
                    width: masked || !Number.isFinite(v) ? 0 : `${Math.max(1, Math.round((v * 60) / max))}%`,
                  }}
                />
                <span>{String(r[r.length - 1] ?? '')}</span>
              </div>
            );
          })}
        </div>
      ) : (
        <Table
          size="small"
          rowKey={(_, i) => String(i)}
          pagination={result.rows.length > 20 ? { pageSize: 20 } : false}
          dataSource={result.rows}
          columns={result.columns.map((c, idx) => ({
            key: c,
            title: header(c),
            render: (_: unknown, row: unknown[]) => (row[idx] === null || row[idx] === undefined ? '' : String(row[idx])),
          }))}
        />
      )}
    </div>
  );
}

/** BR-SAAS-049: build a design on a governed dataset (closed lists only), preview it, save and share it. */
function Designer() {
  const { t, i18n } = useTranslation(ANALYTICS_NS);
  const fb = useFeedback();
  const datasets = useDatasets();
  const designs = useDesigns();
  const create = useCreateDesign();
  const remove = useDeleteDesign();
  const [code, setCode] = useState<string>();
  const dataset = useDataset(code);
  const [dimensions, setDimensions] = useState<string[]>([]);
  const [measures, setMeasures] = useState<Measure[]>([{ aggregate: 'COUNT', column: null }]);
  const [filters, setFilters] = useState<Filter[]>([]);
  const [visualization, setVisualization] = useState<Visualization>('TABLE');
  const [name, setName] = useState('');
  const [shared, setShared] = useState(false);
  const [result, setResult] = useState<{ rendered: Rendered; visualization: Visualization; code: string }>();
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);

  const all = useMemo(() => (datasets.data ?? []).flatMap((m) => m.reports), [datasets.data]);
  useEffect(() => {
    const first = all[0];
    if (!code && first) setCode(first.code);
  }, [all, code]);
  const columns = dataset.data?.columns ?? [];
  const columnOptions = columns.map((c) => ({ value: c.key, label: i18n.language === 'vi' ? c.labelVi : c.labelEn }));
  const spec: Spec = { dimensions, measures, filters };

  const choose = (c: string) => {
    setCode(c);
    setDimensions([]);
    setMeasures([{ aggregate: 'COUNT', column: null }]);
    setFilters([]);
    setResult(undefined);
  };
  const preview = async () => {
    if (!code) return;
    setBusy(true);
    setError(undefined);
    try {
      setResult({ rendered: await analyticsApi.preview(code, spec), visualization, code });
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };
  const save = async () => {
    if (!code || !name.trim()) return;
    try {
      await create.mutateAsync({ name: name.trim(), datasetCode: code, visualization, spec, visibility: shared ? 'TENANT' : 'PRIVATE' });
      fb.saved(t('saved'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const run = async (id: UUID, viz: Visualization, datasetCode: string) => {
    setError(undefined);
    try {
      setResult({ rendered: await analyticsApi.runDesign(id), visualization: viz, code: datasetCode });
    } catch (e) {
      setError(e);
    }
  };

  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <Card>
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('datasetHelp')} />
        <Form layout="vertical">
          <Form.Item label={t('dataset')} htmlFor="analytics-dataset">
            <Select
              id="analytics-dataset"
              loading={datasets.isLoading}
              value={code}
              onChange={choose}
              showSearch
              optionFilterProp="label"
              options={all.map((r) => ({ value: r.code, label: i18n.language === 'vi' ? r.nameVi : r.nameEn }))}
            />
          </Form.Item>
          <Form.Item label={t('dimensions')} htmlFor="analytics-dimensions">
            <Select
              id="analytics-dimensions"
              mode="multiple"
              maxCount={2}
              value={dimensions}
              onChange={setDimensions}
              options={columnOptions}
            />
          </Form.Item>
          <Form.Item label={t('measures')}>
            {measures.map((m, i) => (
              <Space key={i} style={{ marginBottom: 8 }}>
                <Select
                  aria-label={t('aggregate')}
                  style={{ width: 140 }}
                  value={m.aggregate}
                  onChange={(v) => setMeasures(measures.map((x, j) => (j === i ? { ...x, aggregate: v } : x)))}
                  options={AGGREGATES.map((a) => ({ value: a, label: t(`aggregates.${a}`) }))}
                />
                <Select
                  aria-label={t('measureColumn')}
                  style={{ width: 220 }}
                  allowClear
                  value={m.column ?? undefined}
                  onChange={(v) => setMeasures(measures.map((x, j) => (j === i ? { ...x, column: v ?? null } : x)))}
                  options={columnOptions}
                />
                <Button onClick={() => setMeasures(measures.filter((_, j) => j !== i))}>{t('remove')}</Button>
              </Space>
            ))}
            <div>
              <Button onClick={() => setMeasures([...measures, { aggregate: 'SUM', column: null }])}>{t('addMeasure')}</Button>
            </div>
          </Form.Item>
          <Form.Item label={t('filters')}>
            {filters.map((f, i) => (
              <Space key={i} style={{ marginBottom: 8 }}>
                <Select
                  aria-label={t('measureColumn')}
                  style={{ width: 200 }}
                  value={f.column || undefined}
                  onChange={(v) => setFilters(filters.map((x, j) => (j === i ? { ...x, column: v } : x)))}
                  options={columnOptions}
                />
                <Select
                  aria-label={t('operator')}
                  style={{ width: 140 }}
                  value={f.operator}
                  onChange={(v) => setFilters(filters.map((x, j) => (j === i ? { ...x, operator: v } : x)))}
                  options={OPERATORS.map((o) => ({ value: o, label: t(`operators.${o}`) }))}
                />
                {f.operator !== 'EMPTY' && f.operator !== 'NOT_EMPTY' && (
                  <Input
                    aria-label={t('value')}
                    value={f.value ?? ''}
                    onChange={(e) => setFilters(filters.map((x, j) => (j === i ? { ...x, value: e.target.value } : x)))}
                  />
                )}
                <Button onClick={() => setFilters(filters.filter((_, j) => j !== i))}>{t('remove')}</Button>
              </Space>
            ))}
            <div>
              <Button onClick={() => setFilters([...filters, { column: columns[0]?.key ?? '', operator: 'EQ', value: '' }])}>
                {t('addFilter')}
              </Button>
            </div>
          </Form.Item>
          <Form.Item label={t('visualization')} htmlFor="analytics-visualization">
            <Select
              id="analytics-visualization"
              style={{ width: 200 }}
              value={visualization}
              onChange={setVisualization}
              options={VISUALIZATIONS.map((v) => ({ value: v, label: t(`visualizations.${v}`) }))}
            />
          </Form.Item>
          <Space wrap>
            <Button type="primary" onClick={preview} loading={busy} disabled={!code}>
              {t('preview')}
            </Button>
            <Input aria-label={t('name')} placeholder={t('name')} value={name} onChange={(e) => setName(e.target.value)} style={{ width: 260 }} />
            <Space>
              <Switch aria-label={t('visibility')} checked={shared} onChange={setShared} />
              <span>{t('visibility')}</span>
            </Space>
            <Button onClick={save} loading={create.isPending} disabled={!code || !name.trim()}>
              {t('save')}
            </Button>
          </Space>
        </Form>
      </Card>
      {error ? <ProblemAlert error={error} /> : null}
      {result && (
        <Card>
          <ResultView
            result={result.rendered}
            visualization={result.visualization}
            columns={result.code === code ? columns : undefined}
          />
        </Card>
      )}
      <Card title={t('designs')}>
        <Table
          rowKey="id"
          size="small"
          loading={designs.isLoading}
          dataSource={designs.data ?? []}
          pagination={false}
          columns={[
            { title: t('name'), dataIndex: 'name' },
            { title: t('dataset'), dataIndex: 'datasetCode' },
            { title: t('visualization'), render: (_, d) => t(`visualizations.${d.visualization}`) },
            { title: t('visibility'), render: (_, d) => (d.visibility === 'TENANT' ? '✓' : '') },
            { title: '', render: (_, d) => formatDateTime(d.updatedAt) },
            {
              title: '',
              render: (_, d) => (
                <Space>
                  <Button size="small" onClick={() => run(d.id, d.visualization, d.datasetCode)}>
                    {t('run')}
                  </Button>
                  {d.mine && (
                    <ConfirmButton
                      size="small"
                      danger
                      title={t('deleteConfirm')}
                      onConfirm={async () => {
                        try {
                          await remove.mutateAsync(d.id);
                          fb.deleted();
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {t('delete')}
                    </ConfirmButton>
                  )}
                </Space>
              ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}

function DashboardRender({ id }: { id: UUID }) {
  const { t } = useTranslation(ANALYTICS_NS);
  const rendered = useRenderDashboard(id);
  if (rendered.error) return <ProblemAlert error={rendered.error} />;
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {(rendered.data ?? []).map((w, i) => (
        <Card key={i} size="small" title={w.widget.title || w.designName || ''}>
          {w.error ? (
            <Alert type="warning" showIcon message={t('widgetError', { code: w.error })} />
          ) : w.result ? (
            <ResultView result={w.result} visualization={w.visualization} />
          ) : null}
        </Card>
      ))}
    </Space>
  );
}

/** BR-SAAS-050: dashboards shown to the holders of Core roles (default) or of permissions (D-dev4-16 (c)). */
function Dashboards({ canEdit, canDesign }: { canEdit: boolean; canDesign: boolean }) {
  const { t, i18n } = useTranslation(ANALYTICS_NS);
  const fb = useFeedback();
  const dashboards = useDashboards();
  const designs = useDesigns(canEdit && canDesign);
  const create = useCreateDashboard();
  const roleOptions = useAudienceRoles(canEdit && canDesign);
  const [open, setOpen] = useState<UUID>();
  const [name, setName] = useState('');
  const [roles, setRoles] = useState<string[]>([]);
  const [byPermission, setByPermission] = useState(false);
  const [audience, setAudience] = useState<string[]>([]);
  const permissions = byPermission ? audience : [];
  const shared = roles.length > 0 || permissions.length > 0;
  const [widgets, setWidgets] = useState<UUID[]>([]);
  const designOptions = (designs.data ?? [])
    .filter((d) => !shared || d.visibility === 'TENANT')
    .map((d) => ({ value: d.id, label: d.name }));
  const submit = async () => {
    try {
      await create.mutateAsync({
        name: name.trim(),
        audienceRoles: roles,
        audiencePermissions: permissions,
        widgets: widgets.map((designId) => ({ designId })),
      });
      fb.created();
      setName('');
      setRoles([]);
      setAudience([]);
      setWidgets([]);
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <Table
        rowKey="id"
        size="small"
        loading={dashboards.isLoading}
        dataSource={dashboards.data ?? []}
        pagination={false}
        columns={[
          { title: t('dashboardName'), dataIndex: 'name' },
          { title: t('audienceRoles'), render: (_, d) => (d.audienceRoles ?? []).join(', ') },
          { title: t('audience'), render: (_, d) => d.audiencePermissions.join(', ') },
          { title: t('widgets'), render: (_, d) => d.widgets.length },
          {
            title: '',
            render: (_, d) => (
              <Button size="small" onClick={() => setOpen(d.id)}>
                {t('open')}
              </Button>
            ),
          },
        ]}
      />
      {open && <DashboardRender id={open} />}
      {canEdit && canDesign && (
        <Card title={t('newDashboard')}>
          <Form layout="vertical">
            <Form.Item label={t('dashboardName')} htmlFor="dashboard-name">
              <Input id="dashboard-name" value={name} onChange={(e) => setName(e.target.value)} />
            </Form.Item>
            <Form.Item label={t('audienceRoles')} htmlFor="dashboard-roles" extra={t('audienceRolesHelp')}>
              <Select
                id="dashboard-roles"
                mode="multiple"
                loading={roleOptions.isLoading}
                value={roles}
                onChange={setRoles}
                optionFilterProp="label"
                options={(roleOptions.data ?? []).map((r) => ({
                  value: r.code,
                  label: (i18n.language === 'vi' ? r.nameVi : r.nameEn) === r.code ? r.code : `${i18n.language === 'vi' ? r.nameVi : r.nameEn} (${r.code})`,
                }))}
              />
            </Form.Item>
            <Form.Item>
              <Space>
                <Switch aria-label={t('byPermission')} checked={byPermission} onChange={setByPermission} />
                <span>{t('byPermission')}</span>
              </Space>
            </Form.Item>
            {byPermission && (
              <Form.Item label={t('audience')} htmlFor="dashboard-audience">
                <Select id="dashboard-audience" mode="tags" value={audience} onChange={setAudience} tokenSeparators={[',', ' ']} />
              </Form.Item>
            )}
            <Form.Item label={t('widgets')} htmlFor="dashboard-widgets">
              <Select id="dashboard-widgets" mode="multiple" maxCount={12} value={widgets} onChange={setWidgets} options={designOptions} />
            </Form.Item>
            <Button type="primary" onClick={submit} loading={create.isPending} disabled={!name.trim() || widgets.length === 0}>
              {t('save')}
            </Button>
          </Form>
        </Card>
      )}
    </Space>
  );
}

/** BR-SAAS-051: monthly headcount, hires, leavers and turnover — aggregates only, never a person. */
function Metrics() {
  const { t } = useTranslation(ANALYTICS_NS);
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().subtract(11, 'month'), dayjs()]);
  const metrics = useHrMetrics(range[0].format('YYYY-MM'), range[1].format('YYYY-MM'));
  return (
    <Card>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('metricsHelp')} />
      <Space style={{ marginBottom: 12 }}>
        <DatePicker.RangePicker
          picker="month"
          allowClear={false}
          value={range}
          placeholder={[t('from'), t('to')]}
          onChange={(v) => {
            if (v?.[0] && v[1]) setRange([v[0], v[1]]);
          }}
        />
      </Space>
      {metrics.error ? <ProblemAlert error={metrics.error} /> : null}
      <Table
        rowKey="month"
        size="small"
        loading={metrics.isLoading}
        pagination={false}
        dataSource={metrics.data?.months ?? []}
        columns={[
          { title: t('month'), dataIndex: 'month' },
          { title: t('headcount'), dataIndex: 'headcount', align: 'right' },
          { title: t('hires'), dataIndex: 'hires', align: 'right' },
          { title: t('leavers'), dataIndex: 'leavers', align: 'right' },
          { title: t('turnover'), dataIndex: 'turnoverPercent', align: 'right' },
        ]}
      />
    </Card>
  );
}

/** Reports and analytics (Phase 2, dev4): the designer, dashboards and HR analytics, each tab by its permission. */
export function AnalyticsPage() {
  const { t } = useTranslation(ANALYTICS_NS);
  const canDesign = usePermission(P.REPORT_DESIGN_CREATE);
  const canDashboards = usePermission(P.DASHBOARD_VIEW);
  const canEditDashboards = usePermission(P.DASHBOARD_UPDATE);
  const canMetrics = usePermission(P.ANALYTICS_VIEW);
  const items = [
    canDashboards && { key: 'dashboards', label: t('tabDashboards'), children: <Dashboards canEdit={canEditDashboards} canDesign={canDesign} /> },
    canDesign && { key: 'designer', label: t('tabDesigner'), children: <Designer /> },
    canMetrics && { key: 'metrics', label: t('tabMetrics'), children: <Metrics /> },
  ].filter((x): x is { key: string; label: string; children: React.JSX.Element } => !!x);
  return (
    <div>
      <PageHeader title={t('title')} subTitle={t('subTitle')} />
      <Tabs destroyOnHidden items={items} />
    </div>
  );
}
