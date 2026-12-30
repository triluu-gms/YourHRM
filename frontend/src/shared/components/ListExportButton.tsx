import { useState } from 'react';
import { Alert, Button, Modal, Radio, Space, Tooltip, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useMutation } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { http, saveBlob } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { registerNamespace, registerProblemMessages, toUiLanguage, type UiLanguage } from '@/shared/i18n';
import { ProblemAlert } from './ProblemAlert';
import { useSupportSession } from './SupportSessionBanner';
import vi from '@/shared/i18n/vi/list-export.json';
import en from '@/shared/i18n/en/list-export.json';
import viErrors from '@/shared/i18n/vi/list-export-errors.json';
import enErrors from '@/shared/i18n/en/list-export-errors.json';

const NS = 'list-export';
registerNamespace(NS, { vi, en });
registerProblemMessages({ vi: viErrors, en: enErrors });

/** Permission of the generic list export (backend `SaasPermissions.REPORT_EXPORT`); the list's own export right is checked server-side. */
export const LIST_EXPORT_PERMISSION = 'saas.report.export';

export type ListExportFormat = 'xlsx' | 'csv';

/** A filter value as the list sends it (request syntax: ISO dates, UUIDs, enum codes). Empty values are dropped. */
export type ListExportFilterValue = string | number | boolean | null | undefined;

export interface ListExportButtonProps {
  /** The LIST report code the module registered (e.g. `hr.employees`). */
  listCode: string;
  /** The screen's current filters by the list's parameter names. */
  filters: Record<string, ListExportFilterValue>;
  /** The visible column keys in screen order; keys the list does not export are left out by the caller. Empty = all. */
  columns?: string[];
  /** Base of the suggested file name when the server sends none. */
  fileName?: string;
  /** Replaces the default "Export list" label. */
  label?: string;
}

/** Drops empty filters so the backend applies its defaults (`parameters` of `ExportRequest`). */
export function exportFilters(filters: Record<string, ListExportFilterValue>): Record<string, string | number | boolean> {
  const out: Record<string, string | number | boolean> = {};
  for (const [k, v] of Object.entries(filters)) {
    if (v === undefined || v === null || v === '') continue;
    out[k] = v;
  }
  return out;
}

/**
 * The export control of any module's list screen (US-SAAS-049, `ListExportController`): posts the screen's current
 * filters and visible columns to `/saas/exports/lists/{code}` with the chosen format (xlsx | csv) and header language,
 * and saves the file. Hidden without {@link LIST_EXPORT_PERMISSION}; the backend applies the list's data scope and
 * masking, answers 403 `export-not-permitted` without the list's export permission and 422 `export-too-large` over
 * the row limit (both shown in the dialog). "Run in background" queues the same export (BR-SAAS-053, P1 being
 * synchronous for small lists): the file appears in "My exports" and the user is notified when it is ready.
 */
export function ListExportButton({ listCode, filters, columns = [], fileName, label }: ListExportButtonProps) {
  const { t, i18n } = useTranslation(NS);
  const allowed = usePermission(LIST_EXPORT_PERMISSION);
  const [open, setOpen] = useState(false);
  const [format, setFormat] = useState<ListExportFormat>('xlsx');
  const [lang, setLang] = useState<UiLanguage>(toUiLanguage(i18n.language));
  const [saved, setSaved] = useState<string | null>(null);
  const params = exportFilters(filters);
  const impersonating = !!useSupportSession()?.impersonating;

  const exporter = useMutation({
    mutationFn: async () => {
      const { blob, fileName: name } = await http.download(`/saas/exports/lists/${encodeURIComponent(listCode)}`, {
        method: 'POST',
        body: { parameters: params, columns, format, lang },
      });
      const file = name ?? `${fileName ?? listCode.replace(/\W+/g, '-')}.${format}`;
      saveBlob(blob, file);
      return file;
    },
    onSuccess: (file) => setSaved(file),
  });

  // BR-SAAS-053: a long list is built in the background and lands in "My exports" (`ReportExportController`)
  const background = useMutation({
    mutationFn: () => http.post<{ id: string }>(`/saas/report-exports/lists/${encodeURIComponent(listCode)}`, { parameters: params, columns, format, lang }),
  });

  if (!allowed) return null;
  // D-dev3-07: no export while a platform operator views as a user (the backend refuses it too)
  if (impersonating) {
    return (
      <Tooltip title={t('blockedDuringImpersonation')}>
        <Button icon={<DownloadOutlined />} disabled>
          {label ?? t('button')}
        </Button>
      </Tooltip>
    );
  }

  const show = () => {
    exporter.reset();
    background.reset();
    setSaved(null);
    setLang(toUiLanguage(i18n.language));
    setOpen(true);
  };

  return (
    <>
      <Button icon={<DownloadOutlined />} onClick={show}>
        {label ?? t('button')}
      </Button>
      {open ? (
        <Modal
          open
          title={t('title')}
          okText={t('submit')}
          okButtonProps={{ loading: exporter.isPending, icon: <DownloadOutlined /> }}
          onCancel={() => setOpen(false)}
          onOk={() => {
            setSaved(null);
            background.reset();
            exporter.mutate();
          }}
          footer={(_, { OkBtn, CancelBtn }) => (
            <>
              <CancelBtn />
              <Button
                loading={background.isPending}
                disabled={exporter.isPending}
                onClick={() => {
                  setSaved(null);
                  exporter.reset();
                  background.mutate();
                }}
              >
                {t('background')}
              </Button>
              <OkBtn />
            </>
          )}
        >
          <Typography.Paragraph type="secondary">{t('hint')}</Typography.Paragraph>
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            <div>
              <Typography.Text strong id="list-export-format">
                {t('format')}
              </Typography.Text>
              <div>
                <Radio.Group aria-labelledby="list-export-format" value={format} onChange={(e) => setFormat(e.target.value as ListExportFormat)}>
                  <Radio value="xlsx">{t('formatXlsx')}</Radio>
                  <Radio value="csv">{t('formatCsv')}</Radio>
                </Radio.Group>
              </div>
            </div>
            <div>
              <Typography.Text strong id="list-export-lang">
                {t('language')}
              </Typography.Text>
              <div>
                <Radio.Group aria-labelledby="list-export-lang" value={lang} onChange={(e) => setLang(e.target.value as UiLanguage)}>
                  <Radio value="vi">{t('vi')}</Radio>
                  <Radio value="en">{t('en')}</Radio>
                </Radio.Group>
              </div>
            </div>
            <Typography.Text type="secondary">
              {t('filters', { count: Object.keys(params).length })} · {t('columns', { count: columns.length })}
            </Typography.Text>
            {exporter.error ? <ProblemAlert error={exporter.error} /> : null}
            {saved ? <Alert type="success" showIcon message={t('done', { fileName: saved })} /> : null}
            {background.error ? <ProblemAlert error={background.error} /> : null}
            {background.isSuccess ? (
              <Alert
                type="success"
                showIcon
                message={t('queued')}
                description={
                  <Link to="/saas/report-exports" onClick={() => setOpen(false)}>
                    {t('myExports')}
                  </Link>
                }
              />
            ) : null}
          </Space>
        </Modal>
      ) : null}
    </>
  );
}
