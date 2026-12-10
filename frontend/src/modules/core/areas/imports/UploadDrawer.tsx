import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Radio, Select, Space, Typography, Upload } from 'antd';
import { DownloadOutlined, InboxOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { FormDrawer, useFeedback } from '@/shared/components';
import type { UUID } from '@/shared/api';
import { LegalEntitySelect } from '../employer/widgets';
import { IMPORTS_NS } from './i18n';
import { fileLanguage, importsApi, typeName, type ImportJob, type ImportMode } from './api';
import { TemplateColumnsTable } from './components';
import { useImportTypes, useUploadImport } from './queries';

interface Values {
  importType: string;
  mode: ImportMode;
  legalEntityId?: UUID;
  asOfDate?: Dayjs;
}

/**
 * Upload a file (US-CORE-110/111): choose the import type, download its template, choose the mode and scope, drop the
 * file. The backend stores it, scans it, then parses and dry-runs it on a worker; the job page follows the progress.
 */
export function UploadDrawer({
  open,
  initialType,
  onClose,
  onUploaded,
}: {
  open: boolean;
  initialType?: string;
  onClose: () => void;
  onUploaded: (job: ImportJob) => void;
}) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const fb = useFeedback();
  const types = useImportTypes();
  const upload = useUploadImport();
  const [form] = Form.useForm<Values>();
  const [file, setFile] = useState<File | undefined>();
  const [fileError, setFileError] = useState(false);
  const code = Form.useWatch('importType', form);
  const mode = Form.useWatch('mode', form);
  const type = types.data?.find((x) => x.code === code);

  const close = () => {
    form.resetFields();
    setFile(undefined);
    setFileError(false);
    upload.reset();
    onClose();
  };

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      if (!file) setFileError(true);
      return;
    }
    if (!file) {
      setFileError(true);
      return;
    }
    try {
      const job = await upload.mutateAsync({
        file,
        importType: v.importType,
        mode: v.mode,
        legalEntityId: v.legalEntityId ?? null,
        asOfDate: v.mode === 'OPENING_BALANCE' ? (v.asOfDate?.format('YYYY-MM-DD') ?? null) : null,
      });
      fb.done(t('upload.submitted'));
      close();
      onUploaded(job);
    } catch {
      // shown in the drawer
    }
  };

  const downloadTemplate = async (lang: 'vi' | 'en') => {
    if (!code) return;
    try {
      await importsApi.downloadTemplate(code, lang);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={close}
      title={t('upload.title')}
      onSubmit={() => void submit()}
      submitting={upload.isPending}
      error={upload.error}
      submitLabel={t('upload.submit')}
      width={720}
    >
      <Form form={form} layout="vertical" initialValues={{ importType: initialType, mode: 'STANDARD' }}>
        <Form.Item name="importType" label={t('upload.type')} rules={[{ required: true, message: t('upload.typeRequired') }]}>
          <Select
            showSearch
            optionFilterProp="label"
            loading={types.isLoading}
            onChange={() => form.setFieldValue('mode', 'STANDARD')}
            options={(types.data ?? []).map((x) => ({ value: x.code, label: `${typeName(types.data, x.code, i18n.language)} (${x.code})` }))}
          />
        </Form.Item>

        {type ? (
          <Space direction="vertical" style={{ width: '100%', marginBottom: 16 }}>
            <Space wrap>
              <Button icon={<DownloadOutlined />} onClick={() => void downloadTemplate(fileLanguage(i18n.language))}>
                {t('upload.template')}
              </Button>
              <Button type="link" onClick={() => void downloadTemplate(fileLanguage(i18n.language) === 'vi' ? 'en' : 'vi')}>
                {fileLanguage(i18n.language) === 'vi' ? t('upload.templateEn') : t('upload.templateVi')}
              </Button>
              <Typography.Text type="secondary">{t('upload.templateVersion', { version: type.templateVersion })}</Typography.Text>
            </Space>
            <Typography.Text type="secondary">{type.partialCommit ? t('upload.partialCommit') : t('upload.allOrNothing')}</Typography.Text>
            {type.businessKey.length ? (
              <Typography.Text type="secondary">{t('upload.businessKey', { keys: type.businessKey.join(' + ') })}</Typography.Text>
            ) : null}
          </Space>
        ) : null}

        {type?.openingBalance ? (
          <Form.Item name="mode" label={t('upload.mode')} extra={t('upload.modeHint')}>
            <Radio.Group
              options={(['STANDARD', 'OPENING_BALANCE'] as const).map((m) => ({ value: m, label: t(`mode.${m}`) }))}
            />
          </Form.Item>
        ) : (
          <Form.Item name="mode" hidden>
            <input />
          </Form.Item>
        )}

        {mode === 'OPENING_BALANCE' && type?.dependsOn.length ? (
          <Alert
            type="info"
            showIcon
            style={{ marginBottom: 16 }}
            message={t('upload.dependsOn', { types: type.dependsOn.map((d) => typeName(types.data, d, i18n.language)).join(', ') })}
          />
        ) : null}

        <Form.Item name="legalEntityId" label={t('upload.legalEntity')} extra={t('upload.legalEntityHint')}>
          <LegalEntitySelect allowClear />
        </Form.Item>

        {mode === 'OPENING_BALANCE' ? (
          <Form.Item name="asOfDate" label={t('upload.asOfDate')} rules={[{ required: true, message: t('upload.asOfRequired') }]}>
            <DatePicker format="DD/MM/YYYY" style={{ width: 200 }} />
          </Form.Item>
        ) : null}

        <Form.Item
          label={t('upload.file')}
          required
          validateStatus={fileError ? 'error' : undefined}
          help={fileError ? t('upload.fileRequired') : undefined}
        >
          <Upload.Dragger
            accept=".xlsx,.csv"
            maxCount={1}
            fileList={file ? [{ uid: '1', name: file.name, status: 'done' }] : []}
            beforeUpload={(f) => {
              setFile(f);
              setFileError(false);
              return false;
            }}
            onRemove={() => setFile(undefined)}
          >
            <p className="ant-upload-drag-icon">
              <InboxOutlined />
            </p>
            <p className="ant-upload-hint">{t('upload.fileHint')}</p>
          </Upload.Dragger>
        </Form.Item>
      </Form>

      {type ? (
        <TemplateColumnsTable columns={type.columns} title={t('upload.columns')} />
      ) : null}
    </FormDrawer>
  );
}
