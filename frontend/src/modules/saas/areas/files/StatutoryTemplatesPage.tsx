import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Descriptions, Select, Space, Tag, Typography, Upload } from 'antd';
import { CheckCircleOutlined, UploadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem, type ISODate } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { formatValidity } from '@/shared/format';
import type { StatutoryTemplate, TemplateField, TemplateProblem, Validation } from './api';
import { useBilingual, useModuleName } from './common';
import { useInForce, useTemplates, useValidateXml } from './queries';
import { FILES_NS } from './i18n';

/**
 * Statutory templates for the tenant (US-SAAS-050 / 051): the version of a form in force for a period, the published
 * versions, and the validation of an XML file against the XSD of the version in force, every error by line and column.
 */
export function StatutoryTemplatesPage() {
  const { t } = useTranslation(FILES_NS);
  const { t: tc } = useTranslation();
  const pick = useBilingual();
  const moduleName = useModuleName();
  const all = useTemplates();
  const [formCode, setFormCode] = useState<string | undefined>();
  const [month, setMonth] = useState<Dayjs>(dayjs().startOf('month'));
  const period = month.format('YYYY-MM-DD') as ISODate;
  const forms = [...new Map((all.data ?? []).map((x) => [x.formCode, x])).values()];
  const shown = (all.data ?? []).filter((x) => !formCode || x.formCode === formCode);

  return (
    <div>
      <PageHeader title={t('templates.title')} subTitle={t('templates.subTitle')}>
        <Space wrap>
          <Select<string>
            allowClear
            showSearch
            aria-label={t('templates.form')}
            placeholder={t('templates.chooseForm')}
            style={{ width: 320 }}
            value={formCode}
            onChange={setFormCode}
            optionFilterProp="label"
            options={forms.map((f) => ({ value: f.formCode, label: `${f.formCode} · ${pick(f.titleVi, f.titleEn)}` }))}
          />
          <DatePicker
            picker="month"
            format="MM/YYYY"
            allowClear={false}
            aria-label={t('templates.period')}
            placeholder={t('templates.period')}
            value={month}
            onChange={(d) => d && setMonth(d.startOf('month'))}
          />
        </Space>
      </PageHeader>

      {formCode ? (
        <>
          <InForceCard formCode={formCode} period={period} />
          <ValidateCard formCode={formCode} period={period} />
        </>
      ) : (
        <Alert type="info" showIcon message={t('templates.chooseFormHint')} style={{ marginBottom: 16 }} />
      )}

      <Card size="small" title={t('templates.published')} style={{ marginTop: 16 }}>
        <DataTable<StatutoryTemplate>
          data={shown}
          isLoading={all.isLoading}
          error={all.error}
          columns={[
            { title: t('templates.form'), dataIndex: 'formCode' },
            { title: t('templates.version'), dataIndex: 'version' },
            { title: t('templates.titleCol'), dataIndex: 'titleVi', render: (_: string, x) => pick(x.titleVi, x.titleEn) },
            { title: t('templates.module'), dataIndex: 'ownerModule', render: (m: string) => moduleName(m) },
            { title: t('templates.validity'), dataIndex: 'validFrom', render: (_: string, x) => formatValidity(x.validFrom, x.validTo, tc('common.openEnded')) },
            { title: t('templates.outputFormat'), dataIndex: 'outputFormat' },
            { title: t('templates.xsd'), dataIndex: 'hasXsd', render: (h: boolean) => (h ? <Tag color="green">{t('templates.hasXsd')}</Tag> : <Tag>{t('templates.noXsd')}</Tag>) },
          ]}
        />
      </Card>
    </div>
  );
}

function InForceCard({ formCode, period }: { formCode: string; period: ISODate }) {
  const { t } = useTranslation(FILES_NS);
  const { t: tc } = useTranslation();
  const pick = useBilingual();
  const q = useInForce(formCode, period);
  const none = q.error instanceof ApiProblem && q.error.status === 404;
  return (
    <Card size="small" title={t('templates.inForceTitle', { form: formCode, period: dayjs(period).format('MM/YYYY') })} loading={q.isLoading}>
      {none ? <Alert type="warning" showIcon message={t('templates.noneInForce')} /> : q.error ? <ProblemAlert error={q.error} /> : null}
      {q.data ? (
        <>
          <Descriptions size="small" column={{ xs: 1, md: 2 }} bordered>
            <Descriptions.Item label={t('templates.version')}>{q.data.version}</Descriptions.Item>
            <Descriptions.Item label={t('templates.titleCol')}>{pick(q.data.titleVi, q.data.titleEn)}</Descriptions.Item>
            <Descriptions.Item label={t('templates.validity')}>{formatValidity(q.data.validFrom, q.data.validTo, tc('common.openEnded'))}</Descriptions.Item>
            <Descriptions.Item label={t('templates.outputFormat')}>{q.data.outputFormat}</Descriptions.Item>
            <Descriptions.Item label={t('templates.xsd')}>{q.data.hasXsd ? t('templates.hasXsd') : t('templates.noXsd')}</Descriptions.Item>
            <Descriptions.Item label={t('templates.sha256')}>
              <Typography.Text code copyable={!!q.data.contentSha256}>
                {q.data.contentSha256 ? q.data.contentSha256.slice(0, 16) + '…' : '—'}
              </Typography.Text>
            </Descriptions.Item>
          </Descriptions>
          {q.data.fields.length > 0 ? (
            <DataTable<TemplateField>
              rowKey="key"
              style={{ marginTop: 12 }}
              data={q.data.fields}
              columns={[
                { title: t('templates.field'), dataIndex: 'key', render: (_: string, f) => <span title={f.key}>{pick(f.labelVi, f.labelEn, f.key)}</span> },
                { title: t('templates.section'), dataIndex: 'section', render: (s: string) => t(`section.${s}`, { defaultValue: s }) },
                { title: t('templates.fieldType'), dataIndex: 'type', render: (s: string) => t(`fieldType.${s}`, { defaultValue: s }) },
                { title: t('templates.required'), dataIndex: 'required', render: (r: boolean) => (r ? tc('common.yes') : tc('common.no')) },
                { title: t('templates.maxLength'), dataIndex: 'maxLength', render: (m?: number | null) => m ?? '—' },
                { title: t('templates.target'), dataIndex: 'target', render: (x?: string | null) => (x ? <Typography.Text code>{x}</Typography.Text> : '—') },
              ]}
            />
          ) : null}
        </>
      ) : null}
    </Card>
  );
}

function ValidateCard({ formCode, period }: { formCode: string; period: ISODate }) {
  const { t } = useTranslation(FILES_NS);
  const validate = useValidateXml();
  const [file, setFile] = useState<File | null>(null);
  return (
    <Card size="small" title={t('templates.validateTitle')} style={{ marginTop: 16 }}>
      <Typography.Paragraph type="secondary">{t('templates.validateHint', { form: formCode, period: dayjs(period).format('MM/YYYY') })}</Typography.Paragraph>
      <Space wrap>
        <Upload
          accept=".xml,application/xml,text/xml"
          maxCount={1}
          beforeUpload={(f) => {
            setFile(f);
            validate.reset();
            return false;
          }}
          onRemove={() => {
            setFile(null);
            validate.reset();
          }}
          fileList={file ? [{ uid: '1', name: file.name, status: 'done' }] : []}
        >
          <Button icon={<UploadOutlined />}>{t('templates.chooseFile')}</Button>
        </Upload>
        <Button
          type="primary"
          icon={<CheckCircleOutlined />}
          disabled={!file}
          loading={validate.isPending}
          onClick={() => file && validate.mutate({ formCode, period, file })}
        >
          {t('templates.validate')}
        </Button>
      </Space>
      {validate.error ? <ProblemAlert error={validate.error} style={{ marginTop: 12 }} /> : null}
      {validate.data ? <ValidationResult result={validate.data} /> : null}
    </Card>
  );
}

/** The outcome of an XSD check: valid, not checked (no XSD) or every problem with its line and column. */
export function ValidationResult({ result }: { result: Pick<Validation, 'checked' | 'version' | 'problems'> }) {
  const { t } = useTranslation(FILES_NS);
  if (!result.checked) return <Alert type="info" showIcon style={{ marginTop: 12 }} message={t('templates.notChecked')} />;
  if (result.problems.length === 0) {
    return <Alert type="success" showIcon style={{ marginTop: 12 }} message={t('templates.valid', { version: result.version ?? '' })} />;
  }
  return <ProblemList problems={result.problems} version={result.version} />;
}

export function ProblemList({ problems, version }: { problems: TemplateProblem[]; version?: string | null }) {
  const { t } = useTranslation(FILES_NS);
  return (
    <div style={{ marginTop: 12 }}>
      <Alert type="error" showIcon message={t('templates.invalid', { count: problems.length, version: version ?? '' })} style={{ marginBottom: 8 }} />
      <DataTable<TemplateProblem & { __i: number }>
        rowKey="__i"
        size="small"
        data={problems.map((p, i) => ({ ...p, __i: i }))}
        columns={[
          { title: t('problem.line'), dataIndex: 'line', render: (v?: number | null) => v ?? '—' },
          { title: t('problem.column'), dataIndex: 'column', render: (v?: number | null) => v ?? '—' },
          { title: t('problem.field'), dataIndex: 'field', render: (v?: string | null) => (v ? <Typography.Text code>{v}</Typography.Text> : '—') },
          { title: t('problem.row'), dataIndex: 'row', render: (v?: number | null) => v ?? '—' },
          { title: t('problem.message'), dataIndex: 'message' },
        ]}
      />
    </div>
  );
}

