import { useState } from 'react';
import { Button, Card, Input, Modal, Progress, Space, Steps, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { onboardingApi, type OnboardingProgress, type OnboardingStep } from './onboardingApi';
import { GOLIVE_NS } from './i18n';

const KEY = ['saas', 'onboarding'] as const;
const COLOURS: Record<OnboardingStep['status'], string> = { DONE: 'green', MANUAL_DONE: 'blue', SKIPPED: 'default', TODO: 'gold' };

/**
 * Onboarding wizard of a new tenant (BR-SAAS-074): company & legal entity → org structure → policies → employee import
 * → user invitations → go-live checklist, with % progress. Each step links to the screen where the work is done.
 */
export function OnboardingPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const feedback = useFeedback();
  const qc = useQueryClient();
  const progress = useQuery({ queryKey: KEY, queryFn: onboardingApi.progress });
  const set = (data: OnboardingProgress) => qc.setQueryData(KEY, data);
  const done = useMutation({ mutationFn: (code: string) => onboardingApi.done(code), onSuccess: set });
  const skip = useMutation({ mutationFn: ({ code, note }: { code: string; note: string }) => onboardingApi.skip(code, note), onSuccess: set });
  const reopen = useMutation({ mutationFn: (code: string) => onboardingApi.reopen(code), onSuccess: set });
  const [skipping, setSkipping] = useState<OnboardingStep | null>(null);
  const [note, setNote] = useState('');
  const data = progress.data;
  const current = data ? Math.max(0, data.steps.findIndex((s) => s.code === data.nextStep)) : 0;

  const run = (p: Promise<unknown>, message: string) => p.then(() => feedback.done(message), feedback.failed);

  return (
    <div style={{ maxWidth: 960 }}>
      <PageHeader title={t('onboarding.title')} subTitle={t('onboarding.subtitle')} />
      <ProblemAlert error={progress.error} style={{ marginBottom: 12 }} />
      {data ? (
        <>
          <Card size="small" style={{ marginBottom: 16 }}>
            <Space align="center" size="large" wrap>
              <Progress type="circle" percent={data.percent} size={72} />
              <Typography.Text>{t('onboarding.summary', { done: data.done, total: data.total })}</Typography.Text>
              {data.nextStep ? (
                <Typography.Text strong>{t('onboarding.next', { step: t(`onboarding.step.${data.nextStep}.title`) })}</Typography.Text>
              ) : (
                <Tag color="green">{t('onboarding.allDone')}</Tag>
              )}
            </Space>
          </Card>
          <Steps
            direction="vertical"
            current={data.nextStep ? current : data.steps.length}
            items={data.steps.map((s) => ({
              title: (
                <Space wrap>
                  {t(`onboarding.step.${s.code}.title`)}
                  <Tag color={COLOURS[s.status]}>{t(`onboarding.status.${s.status}`)}</Tag>
                </Space>
              ),
              status: s.status === 'TODO' ? (s.code === data.nextStep ? 'process' : 'wait') : 'finish',
              description: (
                <div data-testid={`step-${s.code}`}>
                  <Typography.Paragraph type="secondary" style={{ marginBottom: 4 }}>
                    {t(`onboarding.step.${s.code}.hint`)}
                  </Typography.Paragraph>
                  {s.code === 'GO_LIVE' && s.status === 'TODO' ? <Progress percent={s.percent} size="small" style={{ maxWidth: 240 }} /> : null}
                  {s.signalAvailable && s.count != null && s.code !== 'GO_LIVE' ? (
                    <Typography.Paragraph style={{ marginBottom: 4 }}>{t('onboarding.count', { count: s.count, needed: s.needed })}</Typography.Paragraph>
                  ) : null}
                  {!s.signalAvailable ? (
                    <Typography.Paragraph type="secondary" style={{ marginBottom: 4 }}>
                      {t('onboarding.noSignal')}
                    </Typography.Paragraph>
                  ) : null}
                  {s.note ? <Typography.Paragraph italic style={{ marginBottom: 4 }}>{s.note}</Typography.Paragraph> : null}
                  {s.setAt ? (
                    <Typography.Paragraph type="secondary" style={{ marginBottom: 4 }}>
                      {t('onboarding.setAt', { at: formatDateTime(s.setAt) })}
                    </Typography.Paragraph>
                  ) : null}
                  <Space wrap>
                    <Link to={s.path}>{t('onboarding.open')}</Link>
                    <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                      {s.status === 'TODO' ? (
                        <>
                          <Button size="small" onClick={() => void run(done.mutateAsync(s.code), t('onboarding.marked'))}>
                            {t('onboarding.markDone')}
                          </Button>
                          <Button size="small" onClick={() => { setNote(''); setSkipping(s); }}>
                            {t('onboarding.skip')}
                          </Button>
                        </>
                      ) : s.status !== 'DONE' ? (
                        <Button size="small" onClick={() => void run(reopen.mutateAsync(s.code), t('onboarding.reopened'))}>
                          {t('onboarding.reopen')}
                        </Button>
                      ) : null}
                    </PermissionGate>
                  </Space>
                </div>
              ),
            }))}
          />
        </>
      ) : null}
      <Modal
        open={skipping !== null}
        title={skipping ? t('onboarding.skipTitle', { step: t(`onboarding.step.${skipping.code}.title`) }) : ''}
        okText={t('onboarding.skip')}
        okButtonProps={{ disabled: note.trim().length === 0, loading: skip.isPending }}
        onCancel={() => setSkipping(null)}
        onOk={() =>
          skipping &&
          void run(skip.mutateAsync({ code: skipping.code, note: note.trim() }), t('onboarding.skipped')).then(() => setSkipping(null))
        }
      >
        <Input.TextArea aria-label={t('onboarding.skipReason')} placeholder={t('onboarding.skipReason')} rows={3} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </div>
  );
}
