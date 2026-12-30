import { Alert, Button, Card, Form, Result, Skeleton, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { applyFieldErrors } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { ExitInterviewDetails, ExitInterviewFields, toExitRequest, type ExitValues } from './OffboardingSection';
import { useMyExitInterview, useSubmitMyExitInterview } from './offboardingQueries';
import { NS } from './parts';

/**
 * ESS exit interview (BR-PPL-062): the leaver answers the optional survey once invited, or declines it. The answers
 * are seen by HR only with hr.exit_interview.view (audited).
 */
export function MyExitInterviewPage() {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const query = useMyExitInterview();
  const submit = useSubmitMyExitInterview();
  const [form] = Form.useForm<ExitValues>();

  if (query.isLoading) return <Skeleton active />;
  if (query.error) return <Result status="warning" title={t('exit.myTitle')} extra={<ProblemAlert error={query.error} />} />;
  const x = query.data;

  const send = async (declined: boolean) => {
    const v = declined ? { declined: true } : await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await submit.mutateAsync(toExitRequest(v));
      fb.done(declined ? t('exit.declinedDone') : t('exit.thanks'));
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <div>
      <PageHeader title={t('exit.myTitle')} subTitle={t('exit.myIntro')} />
      {!x ? (
        <Result status="info" title={t('exit.noInvitation')} />
      ) : x.status !== 'INVITED' ? (
        <Card>
          <Alert type="success" showIcon message={t('exit.answered')} style={{ marginBottom: 16 }} />
          <ExitInterviewDetails interview={x} />
        </Card>
      ) : (
        <Card>
          {submit.error ? <ProblemAlert error={submit.error} style={{ marginBottom: 16 }} /> : null}
          <Alert type="info" showIcon message={t('exit.optionalHint')} style={{ marginBottom: 16 }} />
          <Form<ExitValues> form={form} layout="vertical">
            <ExitInterviewFields allowDecline={false} />
          </Form>
          <PermissionGate anyOf={P.ESS_REQUEST}>
            <Space>
              <Button type="primary" loading={submit.isPending} onClick={() => void send(false)}>
                {t('exit.submit')}
              </Button>
              <Button disabled={submit.isPending} onClick={() => void send(true)}>
                {t('exit.decline')}
              </Button>
            </Space>
          </PermissionGate>
        </Card>
      )}
    </div>
  );
}
