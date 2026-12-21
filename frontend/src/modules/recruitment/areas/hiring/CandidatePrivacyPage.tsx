import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, Space, Table } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import type { LegalHold, RetentionResult } from './api';
import { useHolds, usePrivacyActions } from './queries';
import { NS, ReasonButton } from './components';

/** `/recruitment/candidate-privacy`: legal holds (BR-REC-062) and the retention run (BR-REC-061, NFR-REC-009). */
export function CandidatePrivacyPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const holds = useHolds();
  const actions = usePrivacyActions();
  const [result, setResult] = useState<RetentionResult | null>(null);
  const [form] = Form.useForm<{ candidateId: string; reason: string; reviewOn?: Dayjs | null }>();

  const retention = (dryRun: boolean) =>
    actions.retention.mutateAsync(dryRun).then(setResult).catch(feedback.failed);

  return (
    <div>
      <PageHeader title={t('privacy.title')} subTitle={t('privacy.subTitle')} />
      <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
        <Card size="small" title={t('privacy.placeHold')} style={{ marginBottom: 16 }}>
          <Form
            form={form}
            layout="inline"
            onFinish={(v) =>
              actions.place
                .mutateAsync({ candidateId: v.candidateId.trim(), reason: v.reason, reviewOn: v.reviewOn ? v.reviewOn.format(ISO_DATE) : null })
                .then(() => {
                  feedback.done(t('privacy.placed'));
                  form.resetFields();
                })
                .catch(feedback.failed)
            }
          >
            <Form.Item name="candidateId" label={t('privacy.candidateId')} rules={[{ required: true }]}>
              <Input style={{ width: 320 }} />
            </Form.Item>
            <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, message: t('common.reasonRequired') }]}>
              <Input style={{ width: 280 }} />
            </Form.Item>
            <Form.Item name="reviewOn" label={t('privacy.reviewOn')}>
              <DatePicker />
            </Form.Item>
            <Button htmlType="submit" type="primary" loading={actions.place.isPending}>
              {t('privacy.placeHold')}
            </Button>
          </Form>
        </Card>
      </PermissionGate>
      <Card size="small" title={t('privacy.holds')} style={{ marginBottom: 16 }}>
        {holds.error ? <ProblemAlert error={holds.error} style={{ marginBottom: 12 }} /> : null}
        <Table<LegalHold>
          rowKey="id"
          size="middle"
          loading={holds.isLoading}
          dataSource={holds.data ?? []}
          pagination={false}
          columns={[
            { title: t('privacy.candidateId'), dataIndex: 'candidateId' },
            { title: t('common.reason'), dataIndex: 'reason' },
            { title: t('privacy.reviewOn'), render: (_, h) => formatDate(h.reviewOn) },
            { title: t('common.date'), render: (_, h) => formatDateTime(h.placedAt) },
            {
              title: t('common.actions'),
              render: (_, h) => (
                <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
                  <ReasonButton
                    size="small"
                    label={t('privacy.release')}
                    onConfirm={(reason) =>
                      actions.release.mutateAsync({ holdId: h.id, reason }).then(() => feedback.done(t('privacy.released'))).catch(feedback.failed)
                    }
                  />
                </PermissionGate>
              ),
            },
          ]}
        />
      </Card>
      <PermissionGate anyOf={P.PRIVACY_UPDATE}>
        <Card size="small" title={t('privacy.retention')}>
          <Space direction="vertical" style={{ width: '100%' }}>
            <Space>
              <Button loading={actions.retention.isPending} onClick={() => void retention(true)}>
                {t('privacy.dryRun')}
              </Button>
              <ConfirmButton danger title={t('privacy.applyConfirm')} onConfirm={() => retention(false)}>
                {t('privacy.apply')}
              </ConfirmButton>
            </Space>
            {result ? (
              <Alert
                type={result.dryRun ? 'info' : 'success'}
                showIcon
                message={t('privacy.result', { eligible: result.eligible, held: result.held, applied: result.applied })}
              />
            ) : null}
          </Space>
        </Card>
      </PermissionGate>
    </div>
  );
}
