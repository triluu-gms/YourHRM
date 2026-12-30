import { useState } from 'react';
import { Alert, Button, Col, Form, Input, InputNumber, Modal, Row, Select, Space, Tag, Typography } from 'antd';
import { FileExcelOutlined, PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { saveBlob } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import {
  LAYOUT_FIELDS,
  STANDARD_IMPORT_TYPE,
  parseValues,
  useConvertPunchFile,
  usePreviewPunchFile,
  usePunchLayouts,
  useSavePunchLayout,
  type LayoutPreview,
  type PunchLayoutView,
  type StandardRow,
} from './layoutsApi';
import { NS } from './components';

/**
 * Tenant-defined punch file layouts (P2C US-ATT-017 / BR-ATT-021): map the headers of any clock export to the punch
 * fields, preview a file, and convert it into the standard workbook that is then imported with Core's
 * `ATT_PUNCH_EXCEL` (dedup, enrolment mapping and quarantine as usual). Biometric columns are refused.
 */
export function PunchLayoutsPage() {
  const { t } = useTranslation(NS);
  const q = usePunchLayouts();
  const canEdit = usePermission(P.DEVICE_UPDATE);
  const [editing, setEditing] = useState<{ layout: PunchLayoutView | null } | null>(null);
  const [converting, setConverting] = useState<PunchLayoutView | null>(null);

  return (
    <div>
      <PageHeader title={t('layouts.title')} subTitle={t('layouts.subtitle')} />
      <PermissionGate anyOf={P.DEVICE_UPDATE}>
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setEditing({ layout: null })}>
          {t('layouts.create')}
        </Button>
      </PermissionGate>
      <DataTable<PunchLayoutView>
        rowKey="id"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('layouts.empty') }}
        columns={[
          { title: t('layouts.code'), dataIndex: 'code', render: (c: string) => <code>{c}</code> },
          { title: t('layouts.name'), dataIndex: 'nameVi' },
          {
            title: t('layouts.columns'),
            key: 'cols',
            render: (_, l) =>
              Object.entries(l.columns).map(([k, v]) => (
                <Tag key={k}>
                  {t(`layouts.field.${k}`)}: {v}
                </Tag>
              )),
          },
          { title: t('layouts.status'), dataIndex: 'status', render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'default'}>{t(`layouts.statusValue.${s}`)}</Tag> },
          {
            key: 'actions',
            render: (_, l) => (
              <Space>
                {l.status === 'ACTIVE' ? (
                  <Button size="small" icon={<FileExcelOutlined />} onClick={() => setConverting(l)}>
                    {t('layouts.convert')}
                  </Button>
                ) : null}
                {canEdit ? (
                  <Button size="small" onClick={() => setEditing({ layout: l })}>
                    {t('layouts.edit')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {editing ? <LayoutModal layout={editing.layout} onClose={() => setEditing(null)} /> : null}
      {converting ? <ConvertModal layout={converting} onClose={() => setConverting(null)} /> : null}
    </div>
  );
}

interface LayoutForm {
  code: string;
  nameVi: string;
  nameEn?: string;
  headerRow: number;
  columns: Record<string, string | undefined>;
  datePattern?: string;
  timePattern?: string;
  dateTimePattern?: string;
  directionIn?: string;
  directionOut?: string;
  defaultTerminal?: string;
  status: string;
}

function LayoutModal({ layout, onClose }: { layout: PunchLayoutView | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [form] = Form.useForm<LayoutForm>();
  const save = useSavePunchLayout();
  const fb = useFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    const columns = Object.fromEntries(Object.entries(v.columns ?? {}).filter(([, h]) => h && h.trim()).map(([k, h]) => [k, h!.trim()]));
    try {
      await save.mutateAsync({
        id: layout?.id,
        body: {
          code: layout ? undefined : v.code.trim(),
          nameVi: v.nameVi.trim(),
          nameEn: v.nameEn?.trim() || null,
          headerRow: v.headerRow,
          columns,
          datePattern: v.datePattern?.trim() || null,
          timePattern: v.timePattern?.trim() || null,
          dateTimePattern: v.dateTimePattern?.trim() || null,
          directionIn: parseValues(v.directionIn),
          directionOut: parseValues(v.directionOut),
          defaultTerminal: v.defaultTerminal?.trim() || null,
          status: v.status,
          version: layout?.version,
        },
      });
      fb.done();
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      width={760}
      title={layout ? `${t('layouts.edit')} – ${layout.code}` : t('layouts.create')}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={tc('action.save')}
      cancelText={tc('action.cancel')}
      okButtonProps={{ loading: save.isPending }}
      destroyOnHidden
    >
      {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph type="secondary">{t('layouts.help')}</Typography.Paragraph>
      <Form<LayoutForm>
        form={form}
        layout="vertical"
        initialValues={{
          code: layout?.code,
          nameVi: layout?.nameVi,
          nameEn: layout?.nameEn ?? undefined,
          headerRow: layout?.headerRow ?? 1,
          columns: { ...(layout?.columns ?? {}) },
          datePattern: layout?.datePattern ?? undefined,
          timePattern: layout?.timePattern ?? undefined,
          dateTimePattern: layout?.dateTimePattern ?? undefined,
          directionIn: layout?.directionIn.join(', '),
          directionOut: layout?.directionOut.join(', '),
          defaultTerminal: layout?.defaultTerminal ?? undefined,
          status: layout?.status ?? 'ACTIVE',
        }}
      >
        <Row gutter={12}>
          <Col span={8}>
            <Form.Item name="code" label={t('layouts.code')} rules={[{ required: true, max: 40 }]}>
              <Input aria-label={t('layouts.code')} disabled={!!layout} />
            </Form.Item>
          </Col>
          <Col span={16}>
            <Form.Item name="nameVi" label={t('layouts.name')} rules={[{ required: true, max: 200 }]}>
              <Input aria-label={t('layouts.name')} />
            </Form.Item>
          </Col>
          <Col span={16}>
            <Form.Item name="nameEn" label={t('layouts.nameEn')}>
              <Input aria-label={t('layouts.nameEn')} />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="headerRow" label={t('layouts.headerRow')} rules={[{ required: true }]}>
              <InputNumber<number> aria-label={t('layouts.headerRow')} min={1} max={50} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <Typography.Text strong>{t('layouts.columnsTitle')}</Typography.Text>
        <Row gutter={12} style={{ marginTop: 8 }}>
          {LAYOUT_FIELDS.map((f) => (
            <Col span={12} key={f}>
              <Form.Item name={['columns', f]} label={t(`layouts.field.${f}`)}>
                <Input aria-label={t(`layouts.field.${f}`)} placeholder={t('layouts.headerPlaceholder')} />
              </Form.Item>
            </Col>
          ))}
        </Row>
        <Row gutter={12}>
          <Col span={8}>
            <Form.Item name="datePattern" label={t('layouts.datePattern')}>
              <Input aria-label={t('layouts.datePattern')} placeholder="dd/MM/yyyy" />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="timePattern" label={t('layouts.timePattern')}>
              <Input aria-label={t('layouts.timePattern')} placeholder="HH:mm:ss" />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="dateTimePattern" label={t('layouts.dateTimePattern')}>
              <Input aria-label={t('layouts.dateTimePattern')} placeholder="dd/MM/yyyy HH:mm" />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="directionIn" label={t('layouts.directionIn')}>
              <Input aria-label={t('layouts.directionIn')} placeholder="0, IN, Vào" />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="directionOut" label={t('layouts.directionOut')}>
              <Input aria-label={t('layouts.directionOut')} placeholder="1, OUT, Ra" />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="defaultTerminal" label={t('layouts.defaultTerminal')}>
              <Input aria-label={t('layouts.defaultTerminal')} />
            </Form.Item>
          </Col>
          <Col span={8}>
            <Form.Item name="status" label={t('layouts.status')}>
              <Select
                aria-label={t('layouts.status')}
                options={['ACTIVE', 'INACTIVE'].map((s) => ({ value: s, label: t(`layouts.statusValue.${s}`) }))}
              />
            </Form.Item>
          </Col>
        </Row>
      </Form>
    </Modal>
  );
}

function ConvertModal({ layout, onClose }: { layout: PunchLayoutView; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<LayoutPreview | null>(null);
  const [converted, setConverted] = useState(false);
  const doPreview = usePreviewPunchFile();
  const convert = useConvertPunchFile();
  const error = doPreview.error ?? convert.error;

  const runPreview = async () => {
    if (!file) return;
    try {
      setPreview(await doPreview.mutateAsync({ id: layout.id, file }));
    } catch {
      // shown below
    }
  };
  const runConvert = async () => {
    if (!file) return;
    try {
      const blob = await convert.mutateAsync({ id: layout.id, file });
      saveBlob(blob, `${layout.code}-${file.name.replace(/\.[^.]+$/, '')}-standard.xlsx`);
      setConverted(true);
    } catch {
      // shown below
    }
  };

  return (
    <Modal open width={860} title={`${t('layouts.convertTitle')} – ${layout.code}`} onCancel={onClose} footer={null} destroyOnHidden>
      <Typography.Paragraph type="secondary">{t('layouts.convertHelp')}</Typography.Paragraph>
      <Space wrap style={{ marginBottom: 12 }}>
        <input
          type="file"
          aria-label={t('layouts.file')}
          accept=".csv,.txt,.tsv,.xlsx"
          onChange={(e) => {
            setFile(e.target.files?.[0] ?? null);
            setPreview(null);
            setConverted(false);
          }}
        />
        <Button disabled={!file} loading={doPreview.isPending} onClick={() => void runPreview()}>
          {t('layouts.preview')}
        </Button>
        <Button type="primary" disabled={!file || (preview !== null && preview.convertedRows === 0)} loading={convert.isPending} onClick={() => void runConvert()}>
          {t('layouts.convertDownload')}
        </Button>
      </Space>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {converted ? (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('layouts.converted')}
          description={
            <Link to="/core/imports" search={{ type: STANDARD_IMPORT_TYPE }}>
              {t('layouts.goImport')}
            </Link>
          }
        />
      ) : null}
      {preview ? (
        <>
          <Space wrap style={{ marginBottom: 8 }}>
            <Tag color="green">{t('layouts.convertedRows', { count: preview.convertedRows })}</Tag>
            <Tag color={preview.errors.length ? 'red' : 'default'}>{t('layouts.rowErrors', { count: preview.errors.length })}</Tag>
            {preview.unmappedHeaders.length ? (
              <Typography.Text type="secondary">
                {t('layouts.unmapped')}: {preview.unmappedHeaders.join(', ')}
              </Typography.Text>
            ) : null}
          </Space>
          <DataTable<StandardRow>
            rowKey="sourceRow"
            data={preview.sample}
            isLoading={false}
            columns={[
              { title: t('layouts.sourceRow'), dataIndex: 'sourceRow' },
              { title: t('layouts.field.terminal'), dataIndex: 'terminal' },
              { title: t('layouts.field.enrol_id'), dataIndex: 'enrolId' },
              { title: t('layouts.field.employee_no'), dataIndex: 'employeeNo' },
              { title: t('layouts.field.punch_date'), dataIndex: 'date', render: (d: string) => formatDate(d) },
              { title: t('layouts.field.punch_time'), dataIndex: 'time' },
              { title: t('layouts.field.direction'), dataIndex: 'direction' },
            ]}
          />
          {preview.errors.length ? (
            <Alert
              type="warning"
              style={{ marginTop: 12 }}
              message={t('layouts.errorsTitle')}
              description={
                <ul style={{ margin: 0 }}>
                  {preview.errors.slice(0, 20).map((e) => (
                    <li key={`${e.row}-${e.field}`}>{t('layouts.errorLine', { row: e.row, field: e.field, code: e.code })}</li>
                  ))}
                </ul>
              }
            />
          ) : null}
        </>
      ) : null}
      <div style={{ textAlign: 'right', marginTop: 12 }}>
        <Button onClick={onClose}>{tc('action.close', { defaultValue: 'Close' })}</Button>
      </div>
    </Modal>
  );
}
