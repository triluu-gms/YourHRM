import { useState } from 'react';
import { Button, Card, Col, Form, Input, List, Row, Select, Space, Switch, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { talentPoolsApi, type PoolMember } from './api';
import { useCandidateSearch, usePoolMembers, useRecMutation, useTalentPools } from './queries';
import { NS, useCodeLabel } from './components';

/** Candidate picker backed by the candidate search (name / e-mail / phone). */
function CandidatePicker({ value, onChange }: { value?: UUID; onChange: (v?: UUID) => void }) {
  const { t } = useTranslation(NS);
  const [q, setQ] = useState('');
  const search = useCandidateSearch({ q: q || undefined, limit: 20 });
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      style={{ width: 280 }}
      aria-label={t('field.candidate')}
      placeholder={t('pools.pickCandidate')}
      onSearch={setQ}
      loading={search.isLoading}
      value={value}
      onChange={onChange}
      options={(search.data?.items ?? []).map((c) => ({ value: c.id, label: `${c.fullName}${c.emailMasked ? ` · ${c.emailMasked}` : ''}` }))}
    />
  );
}

/**
 * `/recruitment/talent-pools`: pools and their members (BR-REC-024). Adding needs the candidate's TALENT_POOL consent;
 * members whose consent lapsed are hidden unless "show lapsed" is on (for clean-up).
 */
export function TalentPoolsPage() {
  const { t, i18n } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const pools = useTalentPools();
  const [poolId, setPoolId] = useState<UUID>();
  const [lapsed, setLapsed] = useState(false);
  const [candidate, setCandidate] = useState<UUID>();
  const [creating, setCreating] = useState(false);
  const [form] = Form.useForm();
  const members = usePoolMembers(poolId, lapsed);
  const create = useRecMutation((v: { code: string; nameVi: string; nameEn?: string }) => talentPoolsApi.create(v));
  const add = useRecMutation((c: UUID) => talentPoolsApi.addMember(poolId as UUID, c));
  const remove = useRecMutation((c: UUID) => talentPoolsApi.removeMember(poolId as UUID, c));
  const current = pools.data?.find((p) => p.id === poolId);
  const poolName = (p: { nameVi: string; nameEn?: string | null }) => (i18n.language === 'en' && p.nameEn ? p.nameEn : p.nameVi);

  return (
    <div>
      <PageHeader
        title={t('pools.title')}
        subTitle={t('pools.subTitle')}
        extra={
          <PermissionGate anyOf={P.TALENT_POOL_MANAGE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('pools.new')}
            </Button>
          </PermissionGate>
        }
      />
      {pools.error ? <ProblemAlert error={pools.error} /> : null}
      <Row gutter={16}>
        <Col xs={24} md={8}>
          <Card size="small" title={t('pools.list')}>
            <List
              loading={pools.isLoading}
              dataSource={pools.data ?? []}
              renderItem={(p) => (
                <List.Item
                  style={{ cursor: 'pointer', background: p.id === poolId ? '#e6f4ff' : undefined, paddingInline: 8 }}
                  onClick={() => setPoolId(p.id)}
                >
                  <Space>
                    <Typography.Text strong>{poolName(p)}</Typography.Text>
                    <Tag>{p.memberCount}</Tag>
                  </Space>
                </List.Item>
              )}
            />
          </Card>
        </Col>
        <Col xs={24} md={16}>
          <Card
            size="small"
            title={current ? poolName(current) : t('pools.pickPool')}
            extra={
              current ? (
                <Space>
                  <Switch size="small" checked={lapsed} onChange={setLapsed} aria-label={t('pools.showLapsed')} />
                  <span>{t('pools.showLapsed')}</span>
                </Space>
              ) : null
            }
          >
            {current ? (
              <>
                <PermissionGate anyOf={P.TALENT_POOL_MANAGE}>
                  <Space style={{ marginBottom: 12 }}>
                    <CandidatePicker value={candidate} onChange={setCandidate} />
                    <Button
                      disabled={!candidate}
                      loading={add.isPending}
                      onClick={() =>
                        candidate &&
                        add.mutate(candidate, {
                          onSuccess: () => {
                            feedback.created();
                            setCandidate(undefined);
                          },
                          onError: feedback.failed,
                        })
                      }
                    >
                      {t('pools.addMember')}
                    </Button>
                  </Space>
                </PermissionGate>
                <DataTable<PoolMember>
                  data={members.data}
                  isLoading={members.isLoading}
                  error={members.error}
                  columns={[
                    {
                      title: t('field.candidate'),
                      dataIndex: 'fullName',
                      render: (v: string, m) => (
                        <Link to="/recruitment/candidates/$candidateId" params={{ candidateId: m.candidateId }}>
                          {v}
                        </Link>
                      ),
                    },
                    { title: t('field.skills'), dataIndex: 'skills', render: (s: string[]) => s.slice(0, 4).map((x) => <Tag key={x}>{x}</Tag>) },
                    { title: t('field.lastStage'), dataIndex: 'lastStageType', render: (v: string) => label('stageType', v) },
                    { title: t('field.addedAt'), dataIndex: 'addedAt', render: (v: string) => formatDate(v) },
                    {
                      title: t('field.consent'),
                      dataIndex: 'consentValid',
                      render: (v: boolean) => (v ? <Tag color="green">{t('pools.consentValid')}</Tag> : <Tag color="red">{t('pools.consentLapsed')}</Tag>),
                    },
                    {
                      title: '',
                      key: 'remove',
                      render: (_: unknown, m) => (
                        <PermissionGate anyOf={P.TALENT_POOL_MANAGE}>
                          <ConfirmButton size="small" danger onConfirm={() => remove.mutateAsync(m.candidateId).catch(feedback.failed)}>
                            {t('pools.remove')}
                          </ConfirmButton>
                        </PermissionGate>
                      ),
                    },
                  ]}
                />
              </>
            ) : (
              <Typography.Text type="secondary">{t('pools.pickPool')}</Typography.Text>
            )}
          </Card>
        </Col>
      </Row>
      <FormDrawer
        open={creating}
        onClose={() => setCreating(false)}
        title={t('pools.new')}
        submitting={create.isPending}
        error={create.error}
        onSubmit={() =>
          void form
            .validateFields()
            .then((v) => create.mutateAsync(v))
            .then(() => {
              feedback.created();
              setCreating(false);
            })
            .catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="code" label={t('field.code')} rules={[{ required: true, max: 40 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true, max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="description" label={t('field.description')} rules={[{ max: 1000 }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
