import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { isProblem } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, StatusTag, useFeedback, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDateTime, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { candidatesApi, SOURCE_CHANNELS, type CandidateInput, type SearchHit } from './api';
import { useCandidateSearch, useRecMutation } from './queries';
import { codeOptions, NS, useCodeLabel } from './components';

/** Create a candidate by hand (BR-REC-020); an e-mail already on file answers 409 with the existing candidate. */
function CreateCandidateDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const create = useRecMutation((body: CandidateInput) => candidatesApi.create(body));
  const existing = isProblem(create.error, 'duplicate-candidate')
    ? (create.error.problem as { candidateId?: string }).candidateId
    : undefined;

  const submit = async () => {
    const v = await form.validateFields();
    const r = await create.mutateAsync({
      ...v,
      birthDate: v.birthDate ? v.birthDate.format(ISO_DATE) : null,
      skills: v.skills ?? [],
    });
    feedback.created();
    if (r.possibleDuplicates.length > 0) feedback.done(t('candidate.possibleDuplicates', { count: r.possibleDuplicates.length }));
    form.resetFields();
    onClose();
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('candidate.create')}
      onSubmit={() => void submit().catch(() => undefined)}
      submitting={create.isPending}
      error={existing ? undefined : create.error}
    >
      {existing ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('candidate.duplicateEmail')}
          description={<Link to="/recruitment/candidates/$candidateId" params={{ candidateId: existing }}>{t('candidate.openExisting')}</Link>}
        />
      ) : null}
      <Form form={form} layout="vertical" initialValues={{ sourceChannel: 'MANUAL' }}>
        <Form.Item name="fullName" label={t('field.fullName')} rules={[{ required: true, max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="email" label={t('field.email')} rules={[{ type: 'email', max: 254 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="phone" label={t('field.phone')} rules={[{ max: 30 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="birthDate" label={t('field.birthDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="sourceChannel" label={t('field.source')}>
          <Select options={codeOptions(SOURCE_CHANNELS, (c) => label('source', c))} />
        </Form.Item>
        <Form.Item name="skills" label={t('field.skills')}>
          <Select mode="tags" tokenSeparators={[',']} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** `/recruitment/candidates`: accent-insensitive search with facets (BR-REC-025); contacts are masked. */
export function CandidatesPage() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const paging = usePaging(50);
  const [filter, setFilter] = useState<{ q?: string; source?: string; skills?: string[] }>({});
  const [creating, setCreating] = useState(false);
  const search = useCandidateSearch({ ...filter, limit: paging.size, offset: paging.page * paging.size });

  return (
    <div>
      <PageHeader
        title={t('candidates.title')}
        subTitle={t('candidates.subTitle')}
        extra={
          <PermissionGate anyOf={P.CANDIDATE_MANAGE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('candidate.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space wrap>
          <Input.Search
            allowClear
            placeholder={t('candidates.searchPlaceholder')}
            aria-label={t('candidates.searchPlaceholder')}
            style={{ width: 320 }}
            onSearch={(q) => {
              paging.reset();
              setFilter((f) => ({ ...f, q: q || undefined }));
            }}
          />
          <Select
            allowClear
            placeholder={t('field.source')}
            aria-label={t('field.source')}
            style={{ width: 200 }}
            options={codeOptions(SOURCE_CHANNELS, (c) => label('source', c))}
            onChange={(source?: string) => setFilter((f) => ({ ...f, source }))}
          />
          <Select
            mode="tags"
            allowClear
            placeholder={t('field.skills')}
            aria-label={t('field.skills')}
            style={{ minWidth: 220 }}
            onChange={(skills: string[]) => setFilter((f) => ({ ...f, skills: skills.length ? skills : undefined }))}
          />
        </Space>
      </Card>
      <DataTable<SearchHit>
        data={search.data?.items}
        isLoading={search.isLoading}
        error={search.error}
        paging={{ ...paging, hasMore: search.data?.hasMore ?? false }}
        columns={[
          {
            title: t('field.fullName'),
            dataIndex: 'fullName',
            render: (v: string, r) => (
              <Link to="/recruitment/candidates/$candidateId" params={{ candidateId: r.id }}>
                {v}
              </Link>
            ),
          },
          { title: t('field.email'), dataIndex: 'emailMasked' },
          { title: t('field.phone'), dataIndex: 'phoneMasked' },
          {
            title: t('field.skills'),
            dataIndex: 'skills',
            render: (s: string[]) => s.slice(0, 5).map((x) => <Tag key={x}>{x}</Tag>),
          },
          { title: t('field.source'), dataIndex: 'sourceChannel', render: (v: string) => label('source', v) },
          { title: t('field.applications'), dataIndex: 'applicationCount', align: 'right' },
          { title: t('field.lastApplied'), dataIndex: 'lastAppliedAt', render: (v: string) => formatDateTime(v) },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} labels={{ MERGED: t('candidateStatus.MERGED') }} /> },
        ]}
      />
      <CreateCandidateDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}
