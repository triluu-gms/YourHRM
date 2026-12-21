import { useMemo, useState } from 'react';
import { Alert, Button, Card, Col, Empty, Input, List, Row, Space, Switch, Table, Tag, Tooltip, Typography } from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined, LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, PageHeader, useFeedback, type FormDefinition, type FormLayout, type LayoutItem } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { useShellRegistry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { formLayoutApi, type FormView, type LayoutVersion } from './api';
import { useFormChange, useFormLayoutVersions, useForms } from './queries';
import { FORMS_NS } from './i18n';

/** One row of the editor: a field of the definition with the tenant's settings. */
interface Row {
  key: string;
  labelKey: string;
  locked: boolean;
  labelVi: string;
  labelEn: string;
  hidden: boolean;
}

/** The editor rows from a layout: the layout's order first, then the definition's other fields. */
export function rowsFor(def: FormDefinition, layout: FormLayout | undefined): Row[] {
  const items = new Map((layout?.fields ?? []).map((f, i) => [f.key, { f, i }]));
  return def.fields
    .map((d, i) => {
      const it = items.get(d.key);
      return {
        row: {
          key: d.key,
          labelKey: d.labelKey,
          locked: !!d.locked,
          labelVi: it?.f.labelVi ?? '',
          labelEn: it?.f.labelEn ?? '',
          hidden: !d.locked && !!it?.f.hidden,
        },
        order: it ? it.i : 1000 + i,
      };
    })
    .sort((a, b) => a.order - b.order)
    .map((x) => x.row);
}

/** The layout saved from the editor rows (every field listed, so the order is kept). */
export function layoutOf(rows: Row[]): FormLayout {
  return {
    fields: rows.map((r): LayoutItem => {
      const item: LayoutItem = { key: r.key };
      if (r.labelVi.trim()) item.labelVi = r.labelVi.trim();
      if (r.labelEn.trim()) item.labelEn = r.labelEn.trim();
      if (r.hidden && !r.locked) item.hidden = true;
      return item;
    }),
  };
}

/** No-code form customisation (BR-SAAS-028): forms registered by the modules, versioned layouts. */
export function FormLayoutsPage() {
  const { t } = useTranslation(FORMS_NS);
  const registry = useShellRegistry();
  const forms = useMemo(() => registry.customizableForms ?? [], [registry.customizableForms]);
  const { data: summaries } = useForms();
  const [selected, setSelected] = useState<string | undefined>(undefined);
  const current = forms.find((f) => f.key === selected) ?? forms[0];

  return (
    <>
      <PageHeader title={t('title')} subTitle={t('subTitle')} />
      {forms.length === 0 ? (
        <Empty description={t('none')} />
      ) : (
        <Row gutter={16}>
          <Col xs={24} md={7}>
            <Card title={t('forms')} size="small">
              <List
                dataSource={forms}
                renderItem={(f) => {
                  const s = summaries?.find((x) => x.formKey === f.key);
                  return (
                    <List.Item
                      onClick={() => setSelected(f.key)}
                      style={{ cursor: 'pointer', fontWeight: f.key === current?.key ? 600 : undefined }}
                    >
                      <Space direction="vertical" size={0}>
                        <FormTitle def={f} />
                        <Space size={4}>
                          {s?.published ? <Tag color="green">{t('publishedV', { v: s.published })}</Tag> : <Tag>{t('default')}</Tag>}
                          {s?.draft ? <Tag color="blue">{t('draftV', { v: s.draft })}</Tag> : null}
                        </Space>
                      </Space>
                    </List.Item>
                  );
                }}
              />
            </Card>
          </Col>
          <Col xs={24} md={17}>{current ? <FormEditor key={current.key} def={current} /> : null}</Col>
        </Row>
      )}
    </>
  );
}

function FormTitle({ def }: { def: FormDefinition }) {
  const { t } = useTranslation(def.ns);
  return <span>{t(def.titleKey, { defaultValue: def.key })}</span>;
}

/** Loads the form's versions; the editor starts again from the draft (or the version in use) whenever it changes. */
function FormEditor({ def }: { def: FormDefinition }) {
  const { data } = useFormLayoutVersions(def.key);
  const source = data?.draft ?? data?.published;
  const sourceKey = data ? `${source?.status ?? 'DEFAULT'}-${source?.version ?? 0}-${source?.createdAt ?? ''}` : 'loading';
  return <FormEditorBody key={sourceKey} def={def} data={data} />;
}

function FormEditorBody({ def, data }: { def: FormDefinition; data: FormView | undefined }) {
  const { t } = useTranslation(FORMS_NS);
  const { t: tf } = useTranslation(def.ns);
  const fb = useFeedback();
  const canEdit = usePermission(P.FORM_LAYOUT_UPDATE);
  const source: LayoutVersion | null | undefined = data?.draft ?? data?.published;
  const [rows, setRows] = useState<Row[]>(() => rowsFor(def, source?.layout));
  const [note, setNote] = useState(data?.draft?.note ?? '');

  const save = useFormChange(def.key, () => formLayoutApi.saveDraft(def.key, layoutOf(rows), note || null));
  const publish = useFormChange(def.key, () => formLayoutApi.publish(def.key));
  const discard = useFormChange(def.key, () => formLayoutApi.discardDraft(def.key));
  const reset = useFormChange(def.key, () => formLayoutApi.reset(def.key));
  const revert = useFormChange(def.key, (v: number) => formLayoutApi.revert(def.key, v));

  const update = (i: number, patch: Partial<Row>) => setRows((rs) => rs.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  const move = (i: number, d: -1 | 1) =>
    setRows((rs) => {
      const next = [...rs];
      const [r] = next.splice(i, 1);
      next.splice(i + d, 0, r!);
      return next;
    });

  const editing = data?.draft
    ? t('editingDraft', { v: data.draft.version })
    : data?.published
      ? t('editingPublished')
      : t('editingDefault');

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Card title={<FormTitle def={def} />} extra={<Typography.Text type="secondary">{`${t('editing')}: ${editing}`}</Typography.Text>}>
        <Alert type="info" showIcon message={t('presentationOnly')} style={{ marginBottom: 12 }} />
        <Table<Row>
          size="small"
          pagination={false}
          rowKey="key"
          dataSource={rows}
          columns={[
            {
              title: t('field'),
              key: 'field',
              render: (_, r) => (
                <Space size={4}>
                  {tf(r.labelKey)}
                  {r.locked ? (
                    <Tooltip title={t('locked')}>
                      <LockOutlined aria-label={t('locked')} />
                    </Tooltip>
                  ) : null}
                </Space>
              ),
            },
            {
              title: t('labelVi'),
              key: 'labelVi',
              render: (_, r, i) => (
                <Input
                  aria-label={`${t('labelVi')} ${r.key}`}
                  value={r.labelVi}
                  maxLength={100}
                  disabled={!canEdit}
                  onChange={(e) => update(i, { labelVi: e.target.value })}
                />
              ),
            },
            {
              title: t('labelEn'),
              key: 'labelEn',
              render: (_, r, i) => (
                <Input
                  aria-label={`${t('labelEn')} ${r.key}`}
                  value={r.labelEn}
                  maxLength={100}
                  disabled={!canEdit}
                  onChange={(e) => update(i, { labelEn: e.target.value })}
                />
              ),
            },
            {
              title: t('hidden'),
              key: 'hidden',
              width: 70,
              render: (_, r, i) => (
                <Switch
                  aria-label={`${t('hidden')} ${r.key}`}
                  size="small"
                  checked={r.hidden}
                  disabled={!canEdit || r.locked}
                  onChange={(v) => update(i, { hidden: v })}
                />
              ),
            },
            {
              key: 'move',
              width: 90,
              render: (_, r, i) =>
                canEdit ? (
                  <Space size={0}>
                    <Button size="small" type="text" icon={<ArrowUpOutlined />} aria-label={`${t('moveUp')} ${r.key}`} disabled={i === 0} onClick={() => move(i, -1)} />
                    <Button
                      size="small"
                      type="text"
                      icon={<ArrowDownOutlined />}
                      aria-label={`${t('moveDown')} ${r.key}`}
                      disabled={i === rows.length - 1}
                      onClick={() => move(i, 1)}
                    />
                  </Space>
                ) : null,
            },
          ]}
        />
        {canEdit ? (
          <Space wrap style={{ marginTop: 12 }}>
            <Input placeholder={t('note')} aria-label={t('note')} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} style={{ width: 280 }} />
            <Button onClick={() => save.mutateAsync(undefined).then(() => fb.saved(), fb.failed)} loading={save.isPending}>
              {t('saveDraft')}
            </Button>
            {data?.draft ? (
              <>
                <ConfirmButton type="primary" title={t('publishConfirm')} onConfirm={() => publish.mutateAsync(undefined).then(() => fb.done(), fb.failed)}>
                  {t('publish')}
                </ConfirmButton>
                <ConfirmButton title={t('discardConfirm')} onConfirm={() => discard.mutateAsync(undefined).then(() => fb.deleted(), fb.failed)}>
                  {t('discard')}
                </ConfirmButton>
              </>
            ) : null}
            {data?.published && Object.keys(data.published.layout ?? {}).length > 0 ? (
              <ConfirmButton danger title={t('resetConfirm')} onConfirm={() => reset.mutateAsync(undefined).then(() => fb.done(), fb.failed)}>
                {t('reset')}
              </ConfirmButton>
            ) : null}
          </Space>
        ) : null}
      </Card>
      <Card title={t('versions')} size="small">
        <Table<LayoutVersion>
          size="small"
          pagination={false}
          rowKey="version"
          dataSource={data?.versions ?? []}
          columns={[
            { title: t('version'), dataIndex: 'version', width: 90, render: (v: number) => `v${v}` },
            {
              title: t('status'),
              dataIndex: 'status',
              render: (s: LayoutVersion['status'], v) => (
                <Space size={4}>
                  <Tag color={s === 'PUBLISHED' ? 'green' : s === 'DRAFT' ? 'blue' : 'default'}>{t(`statusName.${s}`)}</Tag>
                  {v.revertedFrom ? <Typography.Text type="secondary">{t('revertedFrom', { v: v.revertedFrom })}</Typography.Text> : null}
                </Space>
              ),
            },
            { title: t('note'), dataIndex: 'note' },
            { title: t('publishedAt'), dataIndex: 'publishedAt', render: (v?: string | null) => (v ? formatDateTime(v) : '') },
            {
              key: 'revert',
              render: (_, v) =>
                canEdit && v.status === 'SUPERSEDED' ? (
                  <ConfirmButton size="small" title={t('revertConfirm', { v: v.version })} onConfirm={() => revert.mutateAsync(v.version).then(() => fb.done(), fb.failed)}>
                    {t('revert')}
                  </ConfirmButton>
                ) : null,
            },
          ]}
        />
      </Card>
    </Space>
  );
}
