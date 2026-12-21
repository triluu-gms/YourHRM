import { useEffect } from 'react';
import { Alert, DatePicker, Form, Input, Select, Skeleton, Tag, Typography } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE } from '@/shared/format';
import { candidatesApi, type CandidateInput, type CandidateView } from './api';
import { useParseProposal, useRecMutation } from './queries';
import { NS } from './components';

function Confidence({ value }: { value: number | null | undefined }) {
  const { t } = useTranslation(NS);
  if (value == null) return null;
  const pct = Math.round(value * 100);
  return <Tag color={pct >= 80 ? 'green' : pct >= 50 ? 'gold' : 'red'}>{t('parse.confidence', { value: pct })}</Tag>;
}

/**
 * Review of a parsed CV (BR-REC-022): the parser only proposes; the recruiter corrects the fields and confirms. An
 * empty field keeps the profile's current value; skills are the union of the profile's and the parsed ones.
 */
export function ParseReviewDrawer({
  candidate,
  fileId,
  onClose,
}: {
  candidate: CandidateView;
  fileId: UUID | undefined;
  onClose: () => void;
}) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const proposal = useParseProposal(candidate.id, fileId);
  const confirm = useRecMutation((fields: CandidateInput) =>
    candidatesApi.confirmParsed(candidate.id, fileId as UUID, fields, candidate.version),
  );
  const p = proposal.data?.parsed;
  const conf = p?.confidence ?? {};

  useEffect(() => {
    if (!p) return;
    form.setFieldsValue({
      fullName: p.fullName ?? undefined,
      email: p.email ?? undefined,
      phone: p.phone ?? undefined,
      birthDate: p.birthDate ? dayjs(p.birthDate) : undefined,
      skills: [...new Set([...candidate.skills, ...(p.skills ?? [])])],
    });
  }, [p, candidate.skills, form]);

  const submit = async () => {
    const v = await form.validateFields();
    const blank = (s?: string) => (s && s.trim() ? s.trim() : null);
    await confirm.mutateAsync({
      fullName: blank(v.fullName),
      email: blank(v.email),
      phone: blank(v.phone),
      birthDate: v.birthDate ? v.birthDate.format(ISO_DATE) : null,
      skills: v.skills ?? [],
    });
    feedback.saved(t('parse.confirmed'));
    onClose();
  };

  const label = (text: string, key: string) => (
    <span>
      {text} <Confidence value={conf[key]} />
    </span>
  );

  return (
    <FormDrawer
      open={!!fileId}
      onClose={onClose}
      title={t('parse.title')}
      submitLabel={t('parse.confirm')}
      onSubmit={() => void submit().catch(() => undefined)}
      submitting={confirm.isPending}
      error={confirm.error}
    >
      {proposal.isLoading ? (
        <Skeleton active />
      ) : proposal.error ? (
        <ProblemAlert error={proposal.error} />
      ) : (
        <>
          <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('parse.hint')} />
          <Typography.Paragraph type="secondary">
            {t('parse.parser', { name: proposal.data?.parser ?? '' })} <Confidence value={p?.overallConfidence} />
          </Typography.Paragraph>
          <Form form={form} layout="vertical">
            <Form.Item name="fullName" label={label(t('field.fullName'), 'fullName')} rules={[{ max: 300 }]}>
              <Input placeholder={candidate.fullName} />
            </Form.Item>
            <Form.Item name="email" label={label(t('field.email'), 'email')} rules={[{ type: 'email', max: 254 }]}>
              <Input placeholder={candidate.emailMasked ?? undefined} />
            </Form.Item>
            <Form.Item name="phone" label={label(t('field.phone'), 'phone')} rules={[{ max: 30 }]}>
              <Input placeholder={candidate.phoneMasked ?? undefined} />
            </Form.Item>
            <Form.Item name="birthDate" label={label(t('field.birthDate'), 'birthDate')}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="skills" label={label(t('field.skills'), 'skills')}>
              <Select mode="tags" tokenSeparators={[',']} />
            </Form.Item>
          </Form>
          {p?.languages?.length ? (
            <Typography.Text type="secondary">
              {t('parse.languages')}: {p.languages.join(', ')}
            </Typography.Text>
          ) : null}
        </>
      )}
    </FormDrawer>
  );
}
