import { useEffect, useState } from 'react';
import { Alert, Button, Checkbox, Divider, Form, Input, Result, Skeleton, Space, Typography, Upload, type UploadFile } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { useMutation, useQuery } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { careerApi, CV_ACCEPT, CV_MAX_BYTES, type ApplyForm, type ApplyResult, type ConsentNotice, type JobDetail } from './api';
import { PUBLIC_NS } from './i18n';
import { AnswerInput, CaptchaField, captchaProvider, isEn, NoticeText, PublicFrame, useErrorText } from './components';
import { jobTitle } from './CareerSitePage';

/** Puts the schema.org `JobPosting` of the job into the page head (NFR-REC-002 SEO) while the page is shown. */
function useJsonLd(jsonLd: Record<string, unknown> | null | undefined) {
  useEffect(() => {
    if (!jsonLd || Object.keys(jsonLd).length === 0) return undefined;
    const el = document.createElement('script');
    el.type = 'application/ld+json';
    el.dataset.rec = 'job-posting';
    el.text = JSON.stringify(jsonLd);
    document.head.appendChild(el);
    return () => el.remove();
  }, [jsonLd]);
}

interface Values {
  fullName: string;
  email?: string;
  phone?: string;
  answers?: Record<string, unknown>;
  consent?: boolean;
  talentPool?: boolean;
}

/**
 * One published job and its apply form (BR-REC-014, BR-REC-020, BR-REC-028, BR-REC-059, NFR-REC-002/003): screening
 * questions (advisory only, never an automatic rejection), CV, the consent notice of the registry (required) and a
 * separate, unticked talent-pool opt-in, CAPTCHA. Without a published notice the form is closed (fail closed).
 */
export function CareerJobPage({ jobId }: { jobId: UUID }) {
  const { t, i18n } = useTranslation(PUBLIC_NS);
  const errorText = useErrorText();
  const en = isEn(i18n.language);
  const detail = useQuery({ queryKey: ['rec-public', 'job', jobId], queryFn: () => careerApi.job(jobId), retry: false });
  const notices = useQuery({ queryKey: ['rec-public', 'notices'], queryFn: careerApi.notices, retry: false });
  useJsonLd(detail.data?.jsonLd);

  const title = detail.data ? jobTitle(detail.data.job, i18n.language) : t('site.title');
  return (
    <PublicFrame title={title}>
      <Link to="/careers">← {t('site.back')}</Link>
      {detail.error ? <Alert type="error" showIcon message={errorText(detail.error)} style={{ marginTop: 16 }} /> : null}
      {detail.isLoading ? <Skeleton active /> : null}
      {detail.data ? (
        <>
          <Typography.Title level={1} style={{ fontSize: 26, marginTop: 16 }}>
            {title}
          </Typography.Title>
          <JobFacts detail={detail.data} />
          <Typography.Title level={2} style={{ fontSize: 18 }}>
            {t('site.description')}
          </Typography.Title>
          <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{(en && detail.data.jdEn) || detail.data.jdVi || '—'}</Typography.Paragraph>
          {detail.data.requirements ? (
            <>
              <Typography.Title level={2} style={{ fontSize: 18 }}>
                {t('site.requirements')}
              </Typography.Title>
              <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{detail.data.requirements}</Typography.Paragraph>
            </>
          ) : null}
          <Divider />
          <ApplySection jobId={jobId} detail={detail.data} notices={notices.data ?? []} noticesLoading={notices.isLoading} />
        </>
      ) : null}
    </PublicFrame>
  );
}

function JobFacts({ detail }: { detail: JobDetail }) {
  const { t } = useTranslation(PUBLIC_NS);
  const j = detail.job;
  const rows: [string, string | null | undefined][] = [
    [t('site.location'), j.locationName],
    [t('site.orgUnit'), j.orgUnitName],
    [t('site.salary'), j.salaryText],
  ];
  return (
    <dl style={{ display: 'grid', gridTemplateColumns: 'max-content 1fr', gap: '4px 16px', margin: '0 0 16px' }}>
      {rows
        .filter(([, v]) => v)
        .map(([k, v]) => (
          <div key={k} style={{ display: 'contents' }}>
            <dt style={{ color: 'rgba(0,0,0,0.65)' }}>{k}</dt>
            <dd style={{ margin: 0 }}>{v}</dd>
          </div>
        ))}
    </dl>
  );
}

function ApplySection({
  jobId,
  detail,
  notices,
  noticesLoading,
}: {
  jobId: UUID;
  detail: JobDetail;
  notices: ConsentNotice[];
  noticesLoading: boolean;
}) {
  const { t, i18n } = useTranslation(PUBLIC_NS);
  const errorText = useErrorText();
  const en = isEn(i18n.language);
  const [form] = Form.useForm<Values>();
  const [cv, setCv] = useState<UploadFile[]>([]);
  const [cvError, setCvError] = useState<string | null>(null);
  const [captcha, setCaptcha] = useState<string | null>(null);
  const [captchaError, setCaptchaError] = useState(false);
  const captchaOn = captchaProvider() !== '';
  const processing = notices.find((n) => n.purpose === 'APPLICATION_PROCESSING');
  const pool = notices.find((n) => n.purpose === 'TALENT_POOL');
  const apply = useMutation({
    mutationFn: ({ body, file }: { body: ApplyForm; file: File | null }) => careerApi.apply(jobId, body, file),
  });

  if (apply.data) return <Done result={apply.data} />;
  if (noticesLoading) return <Skeleton active />;

  const submit = async () => {
    const v = await form.validateFields();
    if (captchaOn && !captcha) {
      setCaptchaError(true);
      return;
    }
    if (!processing) return;
    const screeningAnswers = Object.entries(v.answers ?? {})
      .filter(([, a]) => a !== undefined && a !== null && a !== '')
      .map(([code, answer]) => ({ code, answer }));
    await apply.mutateAsync({
      body: {
        fullName: v.fullName.trim(),
        email: v.email?.trim() || null,
        phone: v.phone?.trim() || null,
        screeningAnswers,
        consent: !!v.consent,
        consentNoticeVersion: String(processing.version),
        captchaToken: captchaOn ? captcha : null,
        talentPoolConsent: !!(pool && v.talentPool),
        talentPoolNoticeVersion: pool && v.talentPool ? String(pool.version) : null,
      },
      file: (cv[0]?.originFileObj as File | undefined) ?? null,
    });
  };

  return (
    <section aria-labelledby="apply-title">
      <Typography.Title level={2} id="apply-title" style={{ fontSize: 20 }}>
        {t('apply.title')}
      </Typography.Title>
      <Typography.Paragraph type="secondary">{t('apply.noAutoReject')}</Typography.Paragraph>
      {!processing ? (
        <Alert type="info" showIcon message={t('apply.noNotice')} />
      ) : (
        <Form form={form} layout="vertical" requiredMark onFinish={() => void submit().catch(() => undefined)}>
          <Form.Item name="fullName" label={t('apply.fullName')} rules={[{ required: true, whitespace: true, max: 300 }]}>
            <Input autoComplete="name" />
          </Form.Item>
          <Form.Item
            name="email"
            label={t('apply.email')}
            rules={[
              { type: 'email', max: 254 },
              ({ getFieldValue }) => ({
                validator: (_, v) =>
                  v || getFieldValue('phone') ? Promise.resolve() : Promise.reject(new Error(t('apply.contactRequired'))),
              }),
            ]}
            extra={t('apply.contactHint')}
          >
            <Input type="email" autoComplete="email" inputMode="email" />
          </Form.Item>
          <Form.Item name="phone" label={t('apply.phone')} rules={[{ max: 30 }]} dependencies={['email']}>
            <Input type="tel" autoComplete="tel" inputMode="tel" onChange={() => void form.validateFields(['email']).catch(() => undefined)} />
          </Form.Item>
          {detail.screeningQuestions.length > 0 ? (
            <fieldset style={{ border: 0, padding: 0, margin: 0 }}>
              <legend style={{ fontWeight: 600, marginBottom: 8 }}>{t('apply.questions')}</legend>
              {detail.screeningQuestions.map((q) => (
                <Form.Item
                  key={q.code}
                  name={['answers', q.code]}
                  label={en && q.textEn ? q.textEn : q.textVi}
                  rules={q.required ? [{ required: true }] : []}
                >
                  <AnswerInput question={q} />
                </Form.Item>
              ))}
            </fieldset>
          ) : null}
          <Form.Item label={t('apply.cv')} validateStatus={cvError ? 'error' : undefined} help={cvError ?? undefined}>
            <Upload
              maxCount={1}
              accept={CV_ACCEPT}
              fileList={cv}
              beforeUpload={(file) => {
                if (file.size > CV_MAX_BYTES) {
                  setCvError(t('apply.cvTooLarge'));
                  return Upload.LIST_IGNORE;
                }
                setCvError(null);
                return false;
              }}
              onChange={({ fileList }) => setCv(fileList.slice(-1))}
            >
              <Button icon={<UploadOutlined />}>{t('apply.chooseCv')}</Button>
            </Upload>
          </Form.Item>
          <NoticeText title={en ? processing.titleEn || processing.titleVi : processing.titleVi} body={en ? processing.bodyEn || processing.bodyVi : processing.bodyVi} />
          <Form.Item
            name="consent"
            valuePropName="checked"
            rules={[{ validator: (_, v) => (v ? Promise.resolve() : Promise.reject(new Error(t('apply.consentRequired')))) }]}
          >
            <Checkbox>{t('apply.consent', { version: processing.version })}</Checkbox>
          </Form.Item>
          {pool ? (
            <>
              <NoticeText title={en ? pool.titleEn || pool.titleVi : pool.titleVi} body={en ? pool.bodyEn || pool.bodyVi : pool.bodyVi} />
              <Form.Item name="talentPool" valuePropName="checked" initialValue={false}>
                <Checkbox>{t('apply.talentPool', { version: pool.version })}</Checkbox>
              </Form.Item>
            </>
          ) : null}
          {captchaOn ? (
            <Form.Item validateStatus={captchaError && !captcha ? 'error' : undefined} help={captchaError && !captcha ? t('apply.captchaRequired') : undefined}>
              <CaptchaField onToken={setCaptcha} />
            </Form.Item>
          ) : null}
          {apply.error ? <Alert type="error" showIcon message={errorText(apply.error)} style={{ marginBottom: 16 }} /> : null}
          <Space>
            <Button type="primary" htmlType="submit" size="large" loading={apply.isPending}>
              {t('apply.submit')}
            </Button>
          </Space>
        </Form>
      )}
    </section>
  );
}

function Done({ result }: { result: ApplyResult }) {
  const { t } = useTranslation(PUBLIC_NS);
  return <Result status="success" title={t('apply.done')} subTitle={result.duplicate ? t('apply.duplicate') : undefined} />;
}
