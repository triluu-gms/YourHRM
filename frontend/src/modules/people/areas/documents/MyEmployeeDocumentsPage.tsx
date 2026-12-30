import { Button } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { documentsApi, type EmployeeDocumentView } from './api';
import { useMyEmployeeDocuments, useOpenLink } from './queries';
import './i18n';

/** ESS "My filed documents" (BR-PPL-133): ESS-visible categories of the caller's own file, signed download links. */
export function MyEmployeeDocumentsPage() {
  const { t } = useTranslation('people-documents');
  const fb = useFeedback();
  const query = useMyEmployeeDocuments();
  const open = useOpenLink();

  return (
    <div>
      <PageHeader title={t('myDocuments.title')} subTitle={t('myDocuments.intro')} />
      <DataTable<EmployeeDocumentView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('repository.empty') }}
        columns={[
          { title: t('common.title'), dataIndex: 'title' },
          { title: t('common.category'), dataIndex: 'categoryCode', render: (c: string) => t(`categoryCodes.${c}`, { defaultValue: c }) },
          { title: t('repository.versionNo'), dataIndex: 'versionNo', align: 'right' },
          { title: t('repository.uploadedAt'), dataIndex: 'createdAt', render: (v: string) => formatDate(v) },
          {
            key: 'actions',
            render: (_, d) => (
              <Button
                type="link"
                size="small"
                icon={<DownloadOutlined />}
                onClick={async () => {
                  try {
                    await open.mutateAsync(() => documentsApi.myLink(d.id));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('common.download')}
              </Button>
            ),
          },
        ]}
      />
    </div>
  );
}
