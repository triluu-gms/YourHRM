import { useState } from 'react';
import { Button, Input, Select, Space, Tag } from 'antd';
import { EyeOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { saveBlob } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { PayStatusTag } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { extensionOf, type BankFileTemplate } from './api';
import { useBankTemplates, usePreviewTemplate, useTemplateStatus } from './queries';
import { TemplateDrawer } from './forms';
import { BANK_NS } from './i18n';

/** Bank file templates (US-PAY-099, BR-PAY-110): tenant and platform templates, versions, activation, sample preview. */
export function TemplatesPage() {
  const { t } = useTranslation(BANK_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const [bankCode, setBankCode] = useState('');
  const [status, setStatus] = useState<string | undefined>();
  const [editing, setEditing] = useState<{ base?: BankFileTemplate } | null>(null);
  const list = useBankTemplates({ bankCode: bankCode.trim() || undefined, status });
  const setTemplateStatus = useTemplateStatus();
  const preview = usePreviewTemplate();
  const canUpdate = usePermission(P.BANKFILE_UPDATE);
  const rows = [...(list.data ?? [])].sort((a, b) => a.code.localeCompare(b.code) || b.templateVersion - a.templateVersion);

  const downloadSample = async (x: BankFileTemplate) => {
    try {
      const blob = await preview.mutateAsync(x.id);
      saveBlob(blob, `${x.code}-v${x.templateVersion}-sample.${extensionOf(x.fileFormat)}`);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('templates.title')}
        subTitle={t('templates.subTitle')}
        extra={
          <PermissionGate anyOf={P.BANKFILE_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing({})}>
              {t('template.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <Input.Search allowClear placeholder={t('field.bankCode')} style={{ width: 200 }} onSearch={setBankCode} />
          <Select
            aria-label={tc('field.status')}
            placeholder={tc('field.status')}
            allowClear
            style={{ width: 160 }}
            value={status}
            onChange={setStatus}
            options={['ACTIVE', 'INACTIVE'].map((s) => ({ value: s, label: t(`templateStatus.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<BankFileTemplate>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('templates.empty') }}
        expandable={{ expandedRowRender: (x) => <pre style={{ margin: 0, fontSize: 12 }}>{JSON.stringify(x.layout, null, 2)}</pre> }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (c: string, x) => (
              <Space>
                <code>{c}</code>
                <Tag>v{x.templateVersion}</Tag>
                {x.global ? <Tag color="purple">{t('template.global')}</Tag> : null}
              </Space>
            ),
          },
          { title: t('field.bankCode'), dataIndex: 'bankCode' },
          { title: t('field.name'), dataIndex: 'name' },
          { title: t('field.fileFormat'), dataIndex: 'fileFormat', render: (f: string) => t(`fileFormat.${f}`, { defaultValue: f }) },
          { title: t('field.transferScope'), dataIndex: 'transferScope', render: (s: string) => t(`scope.${s}`, { defaultValue: s }) },
          { title: t('field.encoding'), dataIndex: 'encoding' },
          { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <PayStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_, x) => (
              <Space>
                <Button size="small" icon={<EyeOutlined />} onClick={() => void downloadSample(x)}>
                  {t('template.preview')}
                </Button>
                {canUpdate && !x.global ? (
                  <>
                    <Button size="small" onClick={() => setEditing({ base: x })}>
                      {t('template.newVersion')}
                    </Button>
                    <ConfirmButton
                      size="small"
                      danger={x.status === 'ACTIVE'}
                      title={x.status === 'ACTIVE' ? t('template.deactivateConfirm') : t('template.activateConfirm')}
                      onConfirm={async () => {
                        try {
                          await setTemplateStatus.mutateAsync({ id: x.id, status: x.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE', version: x.version });
                          fb.saved();
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {x.status === 'ACTIVE' ? t('template.deactivate') : t('template.activate')}
                    </ConfirmButton>
                  </>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {editing ? <TemplateDrawer base={editing.base} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}
