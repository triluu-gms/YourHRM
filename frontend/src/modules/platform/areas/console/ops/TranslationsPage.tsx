import { useState } from 'react';
import { Alert, Button, Card, Input, Select, Space, Tag, Typography, Upload } from 'antd';
import { DownloadOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ApiProblem, saveBlob } from '@/shared/api';
import { DataTable, PageHeader } from '@/shared/components';
import { CONSOLE_NS } from '../i18n';
import { BUNDLE_MODULES, type Bundle, type BundleEntry, type ImportEntry, type ImportReport } from '../api';
import { useExportBundle, useImportBundle } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, useConsoleFeedback } from '../common';

/**
 * Reads an import file: an exported bundle (`{ module, entries }`, reviewed texts edited in place) or a bare array of
 * `{ key, vi, en }`. Only key, vi and en are sent. Throws when the file is not such JSON.
 */
export function parseBundleFile(text: string): ImportEntry[] {
  const parsed = JSON.parse(text) as unknown;
  const list = Array.isArray(parsed) ? parsed : (parsed as { entries?: unknown })?.entries;
  if (!Array.isArray(list)) throw new Error('entries');
  return list.map((e) => {
    const entry = e as { key?: unknown; vi?: unknown; en?: unknown };
    if (typeof entry.key !== 'string' || !entry.key) throw new Error('key');
    return {
      key: entry.key,
      vi: typeof entry.vi === 'string' ? entry.vi : null,
      en: typeof entry.en === 'string' ? entry.en : null,
    };
  });
}

/**
 * Backend translation bundles per module for the vi/en review outside the code (US-SAAS-056, PLATFORM_OPS): export
 * (messages, problem texts, permission names, notice templates) as JSON, then import the reviewed file.
 */
export function TranslationsPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const [module, setModule] = useState<string>('saas');
  const [bundle, setBundle] = useState<Bundle | null>(null);
  const [entries, setEntries] = useState<ImportEntry[] | null>(null);
  const [fileName, setFileName] = useState<string | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [importRef, setImportRef] = useState('');
  const [report, setReport] = useState<ImportReport | null>(null);
  const exp = useExportBundle();
  const imp = useImportBundle();
  const feedback = useConsoleFeedback();

  const doExport = async () => {
    try {
      const b = await exp.mutateAsync(module);
      setBundle(b);
    } catch {
      // shown below
    }
  };
  const download = () => {
    if (!bundle) return;
    saveBlob(new Blob([JSON.stringify(bundle, null, 2)], { type: 'application/json' }), `i18n-${bundle.module}.json`);
  };
  const onFile = async (file: File) => {
    setReport(null);
    setFileName(file.name);
    try {
      setEntries(parseBundleFile(await file.text()));
      setFileError(null);
    } catch {
      setEntries(null);
      setFileError(t('translations.badFile'));
    }
  };
  const doImport = async () => {
    if (!entries) return;
    try {
      const r = await imp.mutateAsync({ module, body: { importRef: importRef.trim() || fileName, entries } });
      setReport(r);
      feedback.done(t('translations.imported', { count: r.stored }));
    } catch {
      // shown below
    }
  };
  const errors = Object.entries(report?.errors ?? {});
  // 422 invalid-bundle carries one error per key (`errors` extension, a map): nothing was stored.
  const rejected =
    imp.error instanceof ApiProblem && imp.error.problem.errors && !Array.isArray(imp.error.problem.errors)
      ? Object.entries(imp.error.problem.errors as Record<string, string>)
      : [];

  return (
    <div>
      <PageHeader title={t('translations.title')} subTitle={t('translations.subTitle')} />
      <Space wrap style={{ marginBottom: 16 }}>
        <Select
          aria-label={t('field.module')}
          style={{ width: 220 }}
          value={module}
          onChange={(m) => {
            setModule(m);
            setBundle(null);
            setReport(null);
          }}
          options={BUNDLE_MODULES.map((m) => ({ value: m, label: t(`bundleModule.${m}`) }))}
        />
      </Space>
      <Card
        size="small"
        title={t('translations.export')}
        style={{ marginBottom: 16 }}
        extra={
          <Space>
            <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
              <Button onClick={() => void doExport()} loading={exp.isPending}>
                {t('translations.load')}
              </Button>
            </PlatformRoleGate>
            <Button icon={<DownloadOutlined />} disabled={!bundle} onClick={download}>
              {t('translations.download')}
            </Button>
          </Space>
        }
      >
        <ConsoleProblem error={exp.error} style={{ marginBottom: 12 }} />
        {bundle ? (
          <DataTable<BundleEntry>
            rowKey="key"
            data={bundle.entries}
            columns={[
              { title: t('translations.key'), dataIndex: 'key', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
              { title: 'vi', dataIndex: 'vi' },
              { title: 'en', dataIndex: 'en' },
              {
                title: t('translations.reviewed'),
                dataIndex: 'reviewed',
                render: (r: boolean) => (r ? <Tag color="green">{t('translations.reviewedYes')}</Tag> : <Tag>{t('translations.reviewedNo')}</Tag>),
              },
            ]}
          />
        ) : (
          <Typography.Text type="secondary">{t('translations.exportHint')}</Typography.Text>
        )}
      </Card>
      <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
        <Card size="small" title={t('translations.import')}>
          <Space wrap align="start">
            <Upload
              accept=".json,application/json"
              maxCount={1}
              showUploadList={false}
              beforeUpload={(file) => {
                void onFile(file);
                return false;
              }}
            >
              <Button icon={<UploadOutlined />}>{t('translations.chooseFile')}</Button>
            </Upload>
            <Input
              aria-label={t('translations.importRef')}
              placeholder={t('translations.importRef')}
              style={{ width: 260 }}
              value={importRef}
              onChange={(e) => setImportRef(e.target.value)}
            />
            <Button type="primary" disabled={!entries} loading={imp.isPending} onClick={() => void doImport()}>
              {t('translations.importButton')}
            </Button>
          </Space>
          {fileName && entries ? (
            <Typography.Paragraph style={{ marginTop: 8 }}>{t('translations.fileReady', { file: fileName, count: entries.length })}</Typography.Paragraph>
          ) : null}
          {fileError ? <Alert type="error" showIcon style={{ marginTop: 8 }} message={fileError} /> : null}
          <ConsoleProblem error={imp.error} style={{ marginTop: 12 }} />
          {rejected.length > 0 ? (
            <ul style={{ marginTop: 8 }} aria-label={t('translations.rejected')}>
              {rejected.map(([k, e]) => (
                <li key={k}>
                  <Typography.Text code>{k}</Typography.Text>: {e}
                </li>
              ))}
            </ul>
          ) : null}
          {report ? (
            <Alert
              style={{ marginTop: 12 }}
              type={errors.length > 0 ? 'warning' : 'success'}
              showIcon
              message={t('translations.imported', { count: report.stored })}
              description={
                errors.length > 0 ? (
                  <ul style={{ margin: 0, paddingLeft: 16 }}>
                    {errors.map(([k, e]) => (
                      <li key={k}>
                        <Typography.Text code>{k}</Typography.Text>: {e}
                      </li>
                    ))}
                  </ul>
                ) : undefined
              }
            />
          ) : null}
        </Card>
      </PlatformRoleGate>
    </div>
  );
}
