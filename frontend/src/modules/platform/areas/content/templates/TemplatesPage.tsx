import { useState } from 'react';
import { Button, Input, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import type { TemplateRow } from './api';
import { useTemplates } from './queries';
import { TemplateDrawer } from './TemplateDrawer';

/** Statutory templates: every version of every form, newest first (BR-SAAS-052, US-SAAS-050). */
export function TemplatesPage() {
  const { t, i18n } = useTranslation(CONTENT_NS);
  const en = i18n.language.startsWith('en');
  const labels = useStatusLabels();
  const navigate = useNavigate();
  const [formCode, setFormCode] = useState('');
  const q = useTemplates(formCode.trim().toUpperCase());
  const [open, setOpen] = useState(false);
  return (
    <div>
      <PageHeader
        title={t('tpl.title')}
        subTitle={t('tpl.subTitle')}
        extra={
          <RoleGate anyOf={R.LEGAL_AUTHOR}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              {t('tpl.new')}
            </Button>
          </RoleGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear aria-label={t('tpl.formCode')} placeholder={t('tpl.formCode')} style={{ width: 220 }} onSearch={setFormCode} />
      </Space>
      <DataTable<TemplateRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(r) => ({ onClick: () => void navigate({ to: '/platform/statutory-templates/$templateId', params: { templateId: r.id } }), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('tpl.formCode'), dataIndex: 'formCode' },
          { title: t('tpl.templateVersion'), dataIndex: 'templateVersion' },
          { title: t('tpl.titleCol'), key: 'title', render: (_: unknown, r) => (en ? r.titleEn : r.titleVi) },
          { title: t('tpl.ownerModule'), dataIndex: 'ownerModule', render: (m: string) => t(`tpl.module.${m}`, { defaultValue: m }) },
          { title: t('tpl.outputFormat'), dataIndex: 'outputFormat' },
          { title: t('tpl.validity'), key: 'validity', render: (_: unknown, r) => `${formatDate(r.validFrom)} – ${r.validTo ? formatDate(r.validTo) : t('legal.openEnded')}` },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={labels} /> },
          { title: t('legal.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => (d ? formatDateTime(d) : '—') },
        ]}
      />
      {open ? (
        <TemplateDrawer
          onClose={() => setOpen(false)}
          onSaved={(row) => void navigate({ to: '/platform/statutory-templates/$templateId', params: { templateId: row.id } })}
        />
      ) : null}
    </div>
  );
}
