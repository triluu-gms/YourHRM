import { useState } from 'react';
import { Button, Card, DatePicker, Drawer, Form, InputNumber, Select, Space, Tag, Typography } from 'antd';
import { DownloadOutlined, HistoryOutlined, SearchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import dayjs, { type Dayjs } from 'dayjs';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { pick } from './api';
import { opsApi, valueText, type ProvenanceQuery, type UsedValue } from './opsApi';
import { useKeyHistory, useLocations, useProvenance } from './queries';
import { LegalEntityName, LegalEntitySelect } from './components';
import { GOLIVE_NS } from './i18n';

export interface ProvenanceSearch {
  packVersion?: number;
  overrideVersion?: number;
  asOf?: string;
  legalEntityId?: string;
}

interface QueryForm {
  packVersion?: number;
  overrideVersion?: number | null;
  asOf?: Dayjs;
  legalEntityId?: UUID;
  locationId?: UUID;
  keys?: string[];
}

const SOURCE_COLOURS: Record<string, string> = { PACK: 'blue', OVERRIDE: 'purple', NONE: 'default' };

/**
 * US-SAAS-037: which legal parameter values a payroll or attendance result used, from the pack and override versions
 * stamped on it, on its date and scope; exportable as CSV. Other screens link here with `?packVersion=&asOf=…`.
 */
export function ProvenancePage({ initial }: { initial?: ProvenanceSearch }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<QueryForm>();
  const fb = useFeedback();
  const start: ProvenanceQuery | null =
    initial?.packVersion && initial.asOf
      ? { packVersion: initial.packVersion, overrideVersion: initial.overrideVersion ?? null, asOf: initial.asOf, legalEntityId: initial.legalEntityId ?? null }
      : null;
  const [query, setQuery] = useState<ProvenanceQuery | null>(start);
  const [historyKey, setHistoryKey] = useState<string | null>(null);
  const q = useProvenance(query);
  const locations = useLocations();
  const le = Form.useWatch('legalEntityId', form);
  const submit = async () => {
    let v: QueryForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setQuery({
      packVersion: v.packVersion as number,
      overrideVersion: v.overrideVersion ?? null,
      asOf: (v.asOf as Dayjs).format('YYYY-MM-DD'),
      legalEntityId: v.legalEntityId ?? null,
      locationId: v.locationId ?? null,
      keys: v.keys?.map((k) => k.trim()).filter(Boolean),
    });
  };
  const p = q.data;
  return (
    <div>
      <PageHeader
        title={t('prov.title')}
        subTitle={t('prov.subTitle')}
        extra={
          <Button icon={<DownloadOutlined />} disabled={!query || !p} onClick={() => query && opsApi.provenanceCsv(query).catch(fb.failed)}>
            {t('prov.csv')}
          </Button>
        }
      />
      <Card size="small" style={{ marginBottom: 12 }}>
        <Form<QueryForm>
          form={form}
          layout="inline"
          initialValues={{
            packVersion: initial?.packVersion,
            overrideVersion: initial?.overrideVersion,
            asOf: initial?.asOf ? dayjs(initial.asOf) : undefined,
            legalEntityId: initial?.legalEntityId,
          }}
          style={{ rowGap: 8 }}
        >
          <Form.Item name="packVersion" label={t('prov.packVersion')} rules={[{ required: true, message: t('prov.packRequired') }]}>
            <InputNumber min={1} precision={0} style={{ width: 110 }} />
          </Form.Item>
          <Form.Item name="overrideVersion" label={t('prov.overrideVersion')}>
            <InputNumber min={1} precision={0} style={{ width: 110 }} />
          </Form.Item>
          <Form.Item name="asOf" label={t('prov.asOf')} rules={[{ required: true, message: t('prov.asOfRequired') }]}>
            <DatePicker format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')}>
            <LegalEntitySelect style={{ width: 240 }} onChange={() => form.setFieldValue('locationId', undefined)} />
          </Form.Item>
          <Form.Item name="locationId" label={t('prov.location')}>
            <Select<UUID>
              allowClear
              showSearch
              optionFilterProp="label"
              disabled={!le}
              style={{ width: 200 }}
              options={(locations.data ?? [])
                .filter((l) => l.legalEntityId === le)
                .map((l) => ({ value: l.id, label: l.current?.name ? `${l.code} – ${l.current.name}` : l.code }))}
            />
          </Form.Item>
          <Form.Item name="keys" label={t('prov.keys')}>
            <Select mode="tags" style={{ minWidth: 240 }} tokenSeparators={[',', ' ']} placeholder={t('prov.keysHint')} />
          </Form.Item>
          <Form.Item>
            <Button type="primary" icon={<SearchOutlined />} onClick={() => void submit()}>
              {t('prov.show')}
            </Button>
          </Form.Item>
        </Form>
      </Card>
      {q.error ? <ProblemAlert error={q.error} style={{ marginBottom: 12 }} /> : null}
      {p ? (
        <Card size="small" style={{ marginBottom: 12 }}>
          <DescriptionList
            size="small"
            column={{ xs: 1, md: 3 }}
            items={[
              { label: t('prov.pack'), value: `v${p.packVersion}${p.packTitle ? ` · ${p.packTitle}` : ''}` },
              { label: t('prov.publishedAt'), value: formatDateTime(p.packPublishedAt) },
              { label: t('prov.overrideVersion'), value: p.overrideVersion ? `v${p.overrideVersion} · ${p.overrideStatus ?? ''}` : t('prov.noOverride') },
              { label: t('prov.asOf'), value: formatDate(p.asOf) },
              { label: t('field.legalEntity'), value: p.legalEntityId ? <LegalEntityName id={p.legalEntityId} /> : t('prov.tenantWide') },
            ]}
          />
        </Card>
      ) : null}
      {query ? (
        <DataTable<UsedValue>
          rowKey="key"
          data={p?.values ?? []}
          isLoading={q.isLoading}
          size="small"
          locale={{ emptyText: t('prov.empty') }}
          columns={[
            { title: t('prov.key'), dataIndex: 'key', render: (k: string) => <code>{k}</code> },
            {
              title: t('prov.source'),
              dataIndex: 'source',
              filters: ['PACK', 'OVERRIDE', 'NONE'].map((s) => ({ text: t(`provSource.${s}`), value: s })),
              onFilter: (v, x) => x.source === v,
              render: (s: string) => <Tag color={SOURCE_COLOURS[s]}>{t(`provSource.${s}`, { defaultValue: s })}</Tag>,
            },
            {
              title: t('prov.value'),
              dataIndex: 'value',
              render: (v: unknown, x) => (
                <Typography.Text code>
                  {valueText(v)}
                  {x.unit ? ` ${x.unit}` : ''}
                </Typography.Text>
              ),
            },
            {
              title: t('prov.statutory'),
              dataIndex: 'statutoryValue',
              render: (v: unknown, x) =>
                v === null || v === undefined ? null : (
                  <Space direction="vertical" size={0}>
                    <Typography.Text>{valueText(v)}</Typography.Text>
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                      {formatDate(x.statutoryFrom)}
                      {x.statutoryTo ? ` – ${formatDate(x.statutoryTo)}` : ''}
                    </Typography.Text>
                  </Space>
                ),
            },
            { title: t('prov.legalRef'), dataIndex: 'legalRef' },
            {
              title: t('prov.override'),
              dataIndex: 'overrideLevel',
              render: (l?: string | null, x?: UsedValue) =>
                l ? (
                  <Space direction="vertical" size={0}>
                    <Tag>{t(`overrideLevel.${l}`, { defaultValue: l })}</Tag>
                    {x?.justification ? <Typography.Text type="secondary" style={{ fontSize: 12 }}>{x.justification}</Typography.Text> : null}
                  </Space>
                ) : null,
            },
            {
              title: '',
              key: 'history',
              align: 'right',
              render: (_: unknown, x) => <Button size="small" icon={<HistoryOutlined />} aria-label={t('prov.history')} onClick={() => setHistoryKey(x.key)} />,
            },
          ]}
        />
      ) : (
        <Typography.Text type="secondary">{t('prov.pick')}</Typography.Text>
      )}
      {historyKey ? <KeyHistoryDrawer paramKey={historyKey} language={i18n.language} onClose={() => setHistoryKey(null)} /> : null}
    </div>
  );
}

function KeyHistoryDrawer({ paramKey, language, onClose }: { paramKey: string; language: string; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useKeyHistory(paramKey);
  const h = q.data;
  const rows = (h?.packs ?? []).flatMap((p) => p.values.map((v, i) => ({ set: `${t('prov.pack')} v${p.packVersion}`, validFrom: v.validFrom, validTo: v.validTo, value: v.value, note: v.legalRef, id: `p${p.packVersion}-${i}` })));
  const overrides = (h?.overrides ?? []).flatMap((o) => o.lines.map((l) => ({ set: `${t('prov.overrideVersion')} v${o.overrideVersion}`, validFrom: l.validFrom, validTo: l.validTo, value: l.value, note: l.justification, id: l.id })));
  return (
    <Drawer open width={760} title={paramKey} onClose={onClose}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {h?.definition ? <Typography.Paragraph type="secondary">{pick(language, h.definition.descriptionVi, h.definition.descriptionEn)}</Typography.Paragraph> : null}
      <DataTable<{ id: string; set: string; validFrom: string; validTo?: string | null; value: unknown; note?: string | null }>
        data={[...rows, ...overrides]}
        isLoading={q.isLoading}
        size="small"
        columns={[
          { title: t('prov.set'), dataIndex: 'set' },
          { title: t('prov.validity'), key: 'validity', render: (_: unknown, r) => `${formatDate(r.validFrom)}${r.validTo ? ` – ${formatDate(r.validTo)}` : ''}` },
          { title: t('prov.value'), dataIndex: 'value', render: (v: unknown) => <Typography.Text code>{valueText(v)}</Typography.Text> },
          { title: t('prov.legalRef'), dataIndex: 'note' },
        ]}
      />
    </Drawer>
  );
}
