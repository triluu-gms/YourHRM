import { useState } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Space, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { RecruitmentPermissions as P } from '../../permissions';
import type { PreboardingItem } from './api';
import { useChecklist, useChecklistActions } from './queries';
import { CodeTag, NS, ReasonButton } from './components';
import { portalUrl } from '../public/PortalLinkButton';

/**
 * `/recruitment/applications/$applicationId/preboarding`: the checklist of an accepted offer (BR-REC-048/049), the
 * candidate portal link, HR verification and the hand-off to People (BR-REC-050).
 */
export function PreboardingPage({ applicationId }: { applicationId: UUID }) {
  const { t, i18n } = useTranslation(NS);
  const feedback = useFeedback();
  const checklist = useChecklist(applicationId);
  const actions = useChecklistActions(applicationId);
  const [link, setLink] = useState<string | null>(null);
  const [hireOpen, setHireOpen] = useState(false);
  const [form] = Form.useForm<{ overrideReason?: string; workPermitStatusCode?: string }>();
  const notOpened = isProblem(checklist.error);
  const data = checklist.data;
  const name = (i: PreboardingItem) => (i18n.language === 'en' && i.nameEn ? i.nameEn : i.nameVi);
  const run = (p: Promise<unknown>, ok?: string) => p.then(() => feedback.done(ok)).catch(feedback.failed);

  return (
    <div>
      <PageHeader
        title={t('preboarding.title')}
        subTitle={t('preboarding.subTitle')}
        extra={
          <Space>
            <PermissionGate anyOf={P.PREBOARDING_VERIFY}>
              <Button onClick={() => actions.portalLink.mutateAsync().then((r) => setLink(portalUrl(r.link))).catch(feedback.failed)}>
                {t('preboarding.portalLink')}
              </Button>
            </PermissionGate>
            <PermissionGate anyOf={P.HIRE_EXECUTE}>
              <Button type="primary" disabled={!data} onClick={() => setHireOpen(true)}>
                {t('preboarding.hire')}
              </Button>
            </PermissionGate>
          </Space>
        }
      />
      {link ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('preboarding.linkCreated')}
          description={<Typography.Text copyable>{link}</Typography.Text>}
        />
      ) : null}
      {notOpened ? (
        <Card>
          <Space direction="vertical">
            <Typography.Text>{t('preboarding.notOpened')}</Typography.Text>
            <PermissionGate anyOf={P.PREBOARDING_VERIFY}>
              <Button type="primary" loading={actions.open.isPending} onClick={() => run(actions.open.mutateAsync())}>
                {t('preboarding.open')}
              </Button>
            </PermissionGate>
          </Space>
        </Card>
      ) : (
        <Card
          title={
            data ? (
              <Space>
                <Tag color={data.ready ? 'green' : 'gold'}>{t(data.ready ? 'preboarding.ready' : 'preboarding.notReady')}</Tag>
              </Space>
            ) : null
          }
        >
          {checklist.error && !notOpened ? <ProblemAlert error={checklist.error} /> : null}
          <Table<PreboardingItem>
            rowKey="id"
            size="middle"
            loading={checklist.isLoading}
            dataSource={data?.items ?? []}
            pagination={false}
            columns={[
              { title: t('preboarding.item'), render: (_, i) => name(i) },
              { title: t('preboarding.mandatory'), render: (_, i) => (i.mandatory ? '✓' : '') },
              { title: t('preboarding.value'), render: (_, i) => (i.valueLast4 ? `•••• ${i.valueLast4}` : i.hasValue ? '••••' : '') },
              { title: t('common.status'), render: (_, i) => <CodeTag group="itemStatus" code={i.status} /> },
              {
                title: t('common.actions'),
                render: (_, i) =>
                  i.status === 'VERIFIED' || i.status === 'WAIVED' ? null : (
                    <PermissionGate anyOf={P.PREBOARDING_VERIFY}>
                      <Space>
                        <Button size="small" disabled={i.status !== 'SUBMITTED'} onClick={() => run(actions.verify.mutateAsync(i.id))}>
                          {t('preboarding.verify')}
                        </Button>
                        <ReasonButton
                          size="small"
                          label={t('preboarding.reject')}
                          disabled={i.status !== 'SUBMITTED'}
                          onConfirm={(reason) => run(actions.reject.mutateAsync({ itemId: i.id, reason }))}
                        />
                        <ReasonButton
                          size="small"
                          label={t('preboarding.waive')}
                          onConfirm={(reason) => run(actions.waive.mutateAsync({ itemId: i.id, reason }))}
                        />
                      </Space>
                    </PermissionGate>
                  ),
              },
            ]}
          />
        </Card>
      )}
      <Modal
        open={hireOpen}
        title={t('preboarding.hireTitle')}
        okText={t('preboarding.hire')}
        confirmLoading={actions.hire.isPending}
        onCancel={() => setHireOpen(false)}
        onOk={() =>
          form.validateFields().then((v) =>
            actions.hire
              .mutateAsync({ overrideReason: v.overrideReason || null, workPermitStatusCode: v.workPermitStatusCode || null })
              .then(() => {
                feedback.done(t('preboarding.hired'));
                setHireOpen(false);
              })
              .catch(feedback.failed),
          ).catch(() => undefined)
        }
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          <Form.Item name="overrideReason" label={t('preboarding.overrideReason')} hidden={data?.ready}>
            <Input.TextArea rows={2} />
          </Form.Item>
          <Form.Item name="workPermitStatusCode" label={t('preboarding.workPermitStatus')}>
            <Input />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
