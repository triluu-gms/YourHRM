import { useState } from 'react';
import { Select, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import type { ReportSummary } from './api';
import { useBilingual, useModuleName } from './common';
import { useCatalogue } from './queries';
import { FILES_NS } from './i18n';

/** The report catalogue of all modules (US-SAAS-046): only the reports the user may run, grouped by module. */
export function ReportCataloguePage() {
  const { t } = useTranslation(FILES_NS);
  const pick = useBilingual();
  const moduleName = useModuleName();
  const [module, setModule] = useState<string | undefined>();
  const all = useCatalogue();
  const q = useCatalogue(module);
  const rows = (q.data ?? []).flatMap((m) => m.reports);
  return (
    <div>
      <PageHeader title={t('catalogue.title')} subTitle={t('catalogue.subTitle')}>
        <Space wrap>
          <Select<string>
            allowClear
            aria-label={t('catalogue.module')}
            placeholder={t('catalogue.allModules')}
            style={{ width: 240 }}
            value={module}
            onChange={setModule}
            options={(all.data ?? []).map((m) => ({ value: m.module, label: `${moduleName(m.module)} (${m.reports.length})` }))}
          />
        </Space>
      </PageHeader>
      <DataTable<ReportSummary>
        rowKey="code"
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          {
            title: t('catalogue.name'),
            dataIndex: 'nameVi',
            render: (_: string, r) => (
              <div>
                <Link to="/saas/reports/$code" params={{ code: r.code }}>
                  {pick(r.nameVi, r.nameEn, r.code)}
                </Link>
                {pick(r.descriptionVi, r.descriptionEn) ? (
                  <div>
                    <Typography.Text type="secondary">{pick(r.descriptionVi, r.descriptionEn)}</Typography.Text>
                  </div>
                ) : null}
              </div>
            ),
          },
          { title: t('catalogue.module'), dataIndex: 'module', render: (m: string) => moduleName(m) },
          {
            title: t('catalogue.kind'),
            dataIndex: 'kind',
            render: (k: string) => <Tag color={k === 'LIST' ? 'blue' : 'purple'}>{t(`kind.${k}`, { defaultValue: k })}</Tag>,
          },
          { title: t('catalogue.category'), dataIndex: 'category', render: (c?: string | null) => (c ? t(`category.${c}`, { defaultValue: c }) : '—') },
          { title: t('catalogue.dataSource'), dataIndex: 'dataSource', render: (s?: string | null) => (s ? t(`dataSource.${s}`, { defaultValue: s }) : '—') },
        ]}
      />
    </div>
  );
}
