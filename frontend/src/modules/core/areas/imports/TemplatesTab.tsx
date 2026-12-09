import { useMemo, useState } from 'react';
import { Button, Input, Space, Tag, Typography } from 'antd';
import { DownloadOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, useFeedback } from '@/shared/components';
import { PermissionGate } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { IMPORTS_NS } from './i18n';
import { fileLanguage, importsApi, typeName, type FileLanguage, type ImportTypeView } from './api';
import { useImportTypes } from './queries';
import { TemplateColumnsTable } from './components';

/** Case-insensitive match on the type code and both names. */
export function matchesImportType(x: ImportTypeView, q: string): boolean {
  const needle = q.trim().toLowerCase();
  return !needle || [x.code, x.nameVi, x.nameEn].some((s) => s.toLowerCase().includes(needle));
}

/**
 * The template catalogue (US-CORE-115): every import type the caller may run, with its Excel template in Vietnamese
 * and English (dropdowns filled from the tenant's own code lists and records), its columns, and a shortcut to upload
 * a file of that type.
 */
export function TemplatesTab({ onUpload }: { onUpload: (code: string) => void }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const fb = useFeedback();
  const types = useImportTypes();
  const [q, setQ] = useState('');
  const [busy, setBusy] = useState<string | undefined>();
  const lang = fileLanguage(i18n.language);
  const other: FileLanguage = lang === 'vi' ? 'en' : 'vi';
  const data = useMemo(() => (types.data ?? []).filter((x) => matchesImportType(x, q)), [types.data, q]);

  const download = async (code: string, l: FileLanguage) => {
    setBusy(`${code}:${l}`);
    try {
      await importsApi.downloadTemplate(code, l);
    } catch (e) {
      fb.failed(e);
    } finally {
      setBusy(undefined);
    }
  };

  return (
    <>
      <Typography.Paragraph type="secondary">{t('templates.intro')}</Typography.Paragraph>
      <Input.Search
        allowClear
        aria-label={t('templates.search')}
        placeholder={t('templates.search')}
        style={{ width: 320, marginBottom: 16 }}
        onChange={(e) => setQ(e.target.value)}
      />
      <DataTable<ImportTypeView>
        rowKey="code"
        data={data}
        isLoading={types.isLoading}
        error={types.error}
        locale={{ emptyText: t('templates.empty') }}
        expandable={{
          expandedRowRender: (x) => <TemplateColumnsTable columns={x.columns} />,
        }}
        columns={[
          {
            title: t('col.type'),
            key: 'name',
            render: (_, x) => (
              <Space direction="vertical" size={0}>
                <span>{typeName(types.data, x.code, i18n.language)}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {x.code}
                </Typography.Text>
              </Space>
            ),
          },
          {
            title: t('templates.module'),
            dataIndex: 'ownerModule',
            render: (m: string) => t(`module.${m}`, { defaultValue: m }),
          },
          {
            title: t('templates.version'),
            dataIndex: 'templateVersion',
          },
          {
            title: t('templates.columns'),
            key: 'columns',
            render: (_, x) =>
              t('templates.columnCount', { total: x.columns.length, required: x.columns.filter((c) => c.required).length }),
          },
          {
            title: t('templates.features'),
            key: 'features',
            render: (_, x) => (
              <Space size={[0, 4]} wrap>
                {x.openingBalance ? <Tag color="purple">{t('mode.OPENING_BALANCE')}</Tag> : null}
                {x.partialCommit ? <Tag>{t('templates.partial')}</Tag> : null}
              </Space>
            ),
          },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_, x) => (
              <Space wrap style={{ justifyContent: 'flex-end' }}>
                <Button
                  size="small"
                  icon={<DownloadOutlined />}
                  loading={busy === `${x.code}:${lang}`}
                  aria-label={t('templates.downloadFor', { type: typeName(types.data, x.code, i18n.language) })}
                  onClick={() => void download(x.code, lang)}
                >
                  {t('upload.template')}
                </Button>
                <Button size="small" type="link" loading={busy === `${x.code}:${other}`} onClick={() => void download(x.code, other)}>
                  {other === 'en' ? t('upload.templateEn') : t('upload.templateVi')}
                </Button>
                <PermissionGate anyOf={P.IMPORT_RUN}>
                  <Button size="small" icon={<UploadOutlined />} onClick={() => onUpload(x.code)}>
                    {t('templates.upload')}
                  </Button>
                </PermissionGate>
              </Space>
            ),
          },
        ]}
      />
    </>
  );
}
