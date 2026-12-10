import { useState } from 'react';
import { Alert, Button, Modal, Radio, Space, Tooltip, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { isProblem } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ProblemAlert } from '@/shared/components';
import { toUiLanguage, type UiLanguage } from '@/shared/i18n';
import type { AuditFilter, ExportFormat } from './api';
import { useAuditExport, useAuditReportForm } from './queries';
import { AUDIT_NS } from './i18n';

/** Permission of every report download in the SaaS framework (`SaasPermissions.REPORT_EXPORT`). */
export const REPORT_EXPORT = 'saas.report.export';

/**
 * Why the audit export is unavailable, or null when it is: the export runs through the SaaS report framework
 * (BR-SAAS-046, report `core.audit_log`), which needs `saas.report.export` and the report in the caller's catalogue
 * (a TENANT-wide `core.audit.view`).
 */
export function exportBlocker(
  canExportReports: boolean,
  form: { isLoading: boolean; error: unknown; data?: { canExport: boolean } },
): 'noPermission' | 'checking' | 'notInCatalogue' | 'cannotExport' | null {
  if (!canExportReports) return 'noPermission';
  if (form.isLoading) return 'checking';
  if (form.error) return isProblem(form.error) && form.error.problem.status === 403 ? 'cannotExport' : 'notInCatalogue';
  if (!form.data?.canExport) return 'cannotExport';
  return null;
}

/** "Export log": the current filters as an xlsx / CSV file of the `core.audit_log` report. */
export function AuditExportButton({ filter }: { filter: AuditFilter }) {
  const { t, i18n } = useTranslation(AUDIT_NS);
  const canExportReports = usePermission(REPORT_EXPORT);
  const form = useAuditReportForm(canExportReports);
  const exporter = useAuditExport();
  const [open, setOpen] = useState(false);
  const [format, setFormat] = useState<ExportFormat>('xlsx');
  const [lang, setLang] = useState<UiLanguage>(toUiLanguage(i18n.language));
  const blocker = exportBlocker(canExportReports, form);

  if (blocker) {
    return (
      <Tooltip title={t(`export.${blocker}`)}>
        <span>
          <Button icon={<DownloadOutlined />} disabled aria-label={`${t('export.button')}: ${t(`export.${blocker}`)}`}>
            {t('export.button')}
          </Button>
        </span>
      </Tooltip>
    );
  }

  return (
    <>
      <Button
        icon={<DownloadOutlined />}
        onClick={() => {
          exporter.reset();
          setLang(toUiLanguage(i18n.language));
          setOpen(true);
        }}
      >
        {t('export.button')}
      </Button>
      {open ? (
        <Modal
          open
          title={t('export.title')}
          okText={t('export.submit')}
          okButtonProps={{ loading: exporter.isPending, icon: <DownloadOutlined /> }}
          onCancel={() => setOpen(false)}
          onOk={() => exporter.mutate({ filter, format, lang })}
        >
          <Typography.Paragraph type="secondary">{t('export.hint')}</Typography.Paragraph>
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            <div>
              <Typography.Text strong id="audit-export-format">
                {t('export.format')}
              </Typography.Text>
              <div>
                <Radio.Group aria-labelledby="audit-export-format" value={format} onChange={(e) => setFormat(e.target.value as ExportFormat)}>
                  <Radio value="xlsx">Excel (.xlsx)</Radio>
                  <Radio value="csv">CSV</Radio>
                </Radio.Group>
              </div>
            </div>
            <div>
              <Typography.Text strong id="audit-export-lang">
                {t('export.language')}
              </Typography.Text>
              <div>
                <Radio.Group aria-labelledby="audit-export-lang" value={lang} onChange={(e) => setLang(e.target.value as UiLanguage)}>
                  <Radio value="vi">{t('export.vi')}</Radio>
                  <Radio value="en">{t('export.en')}</Radio>
                </Radio.Group>
              </div>
            </div>
            {exporter.error ? <ProblemAlert error={exporter.error} /> : null}
            {exporter.data ? <Alert type="success" showIcon message={t('export.done', { fileName: exporter.data })} /> : null}
          </Space>
        </Modal>
      ) : null}
    </>
  );
}
