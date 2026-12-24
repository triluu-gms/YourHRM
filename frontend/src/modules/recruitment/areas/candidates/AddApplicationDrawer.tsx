import { useState } from 'react';
import { App, Form, Input, Radio, Select } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { applicationsApi, candidatesApi, employeeLookupApi, SOURCE_CHANNELS, type IntakeBody } from './api';
import { useRecMutation } from './queries';
import { codeOptions, NS, useCodeLabel } from './components';

type Mode = 'existing' | 'new';

interface Values {
  mode: Mode;
  candidateId?: UUID;
  fullName?: string;
  email?: string;
  phone?: string;
  internalEmploymentId?: UUID;
  sourceChannel: string;
}

/** Candidate search (GET /candidates) as the user types; the value is a candidate id. */
function CandidateSelect(props: { value?: UUID; onChange?: (v: UUID) => void; id?: string }) {
  const { t } = useTranslation(NS);
  const [q, setQ] = useState('');
  const query = useQuery({
    queryKey: ['rec', 'candidates', 'pick', q],
    queryFn: () => candidatesApi.search({ q: q || undefined, status: 'ACTIVE', limit: 20 }),
    staleTime: 30_000,
  });
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={query.isFetching}
      placeholder={t('intake.searchCandidate')}
      options={(query.data?.items ?? []).map((c) => ({ value: c.id, label: c.emailMasked ? `${c.fullName} (${c.emailMasked})` : c.fullName }))}
      {...props}
    />
  );
}

/** Employee search (GET /people/employees, scoped by the backend); the value is an employment id. */
function EmployeeSelect(props: { value?: UUID; onChange?: (v: UUID) => void; id?: string }) {
  const { t } = useTranslation(NS);
  const [q, setQ] = useState('');
  const query = useQuery({
    queryKey: ['rec', 'employee-pick', q],
    queryFn: () => employeeLookupApi.search(q),
    staleTime: 30_000,
  });
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={query.isFetching}
      placeholder={t('intake.searchEmployee')}
      options={(query.data?.items ?? []).map((e) => ({ value: e.employmentId, label: `${e.employeeNo} – ${e.fullName}` }))}
      {...props}
    />
  );
}

/**
 * The recruiter adds an application to this opening (POST /applications, BR-REC-020): an existing candidate, or new
 * candidate details, optionally for an employee (internal applicant). When the backend used an existing profile
 * instead of the details entered (`candidateReused`, D-rec-r5-dev1-03) an info message says so after the save.
 */
export function AddApplicationDrawer({ openingId, open, onClose }: { openingId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const { message } = App.useApp();
  const [form] = Form.useForm<Values>();
  const mode = Form.useWatch('mode', form) ?? 'new';
  const add = useRecMutation((body: IntakeBody) => applicationsApi.intake(body));

  const submit = async () => {
    const v = await form.validateFields();
    const body: IntakeBody = {
      openingId,
      sourceChannel: v.sourceChannel,
      internalEmploymentId: v.internalEmploymentId ?? null,
      ...(v.mode === 'existing'
        ? { candidateId: v.candidateId }
        : { candidate: { fullName: v.fullName, email: v.email || null, phone: v.phone || null } }),
    };
    const r = await add.mutateAsync(body);
    feedback.created();
    if (r.candidateReused) void message.info(t('intake.reused'), 8);
    if (r.possibleDuplicates.length > 0) feedback.done(t('candidate.possibleDuplicates', { count: r.possibleDuplicates.length }));
    form.resetFields();
    onClose();
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('intake.title')}
      submitting={add.isPending}
      error={add.error}
      onSubmit={() => void submit().catch(() => undefined)}
    >
      <Form form={form} layout="vertical" initialValues={{ mode: 'new', sourceChannel: 'MANUAL' }}>
        <Form.Item name="mode" label={t('intake.mode')}>
          <Radio.Group
            options={[
              { value: 'new', label: t('intake.modeNew') },
              { value: 'existing', label: t('intake.modeExisting') },
            ]}
          />
        </Form.Item>
        {mode === 'existing' ? (
          <Form.Item name="candidateId" label={t('intake.candidate')} rules={[{ required: true }]}>
            <CandidateSelect />
          </Form.Item>
        ) : (
          <>
            <Form.Item name="fullName" label={t('field.fullName')} rules={[{ required: true, max: 300 }]}>
              <Input />
            </Form.Item>
            <Form.Item name="email" label={t('field.email')} rules={[{ type: 'email', max: 254 }]}>
              <Input />
            </Form.Item>
            <Form.Item name="phone" label={t('field.phone')} rules={[{ max: 30 }]}>
              <Input />
            </Form.Item>
          </>
        )}
        <Form.Item name="internalEmploymentId" label={t('intake.employee')} extra={t('intake.employeeHint')}>
          <EmployeeSelect />
        </Form.Item>
        <Form.Item name="sourceChannel" label={t('field.source')}>
          <Select options={codeOptions(SOURCE_CHANNELS, (c) => label('source', c))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
