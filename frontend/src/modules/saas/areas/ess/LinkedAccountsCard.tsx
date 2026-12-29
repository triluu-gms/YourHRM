import { useState } from 'react';
import { Alert, App, Button, Card, Input, List, Space, Tag, Typography } from 'antd';
import { LinkOutlined, SwapOutlined } from '@ant-design/icons';
import { useRouterState } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { isProblem } from '@/shared/api';
import { reauthenticate } from '@/shared/auth';
import { ConfirmButton, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { IdentityLink, TenantChoice } from './api';
import { useLinkCode, useLinkCommands, useMyLinks, useMyTenants } from './queries';
import { ESS_NS } from './i18n';

const cardStyle = { marginBottom: 16 };

/**
 * My accounts in other tenants (BR-SAAS-044). Accounts are linked only on purpose: a one-time code made in the account
 * to link, entered (with a fresh MFA sign-in) in the other one. Linked tenants can then be switched to with one
 * sign-in; an unlink gives the account back its own sign-in.
 */
export function LinkedAccountsCard() {
  const { t } = useTranslation(ESS_NS);
  const { modal } = App.useApp();
  const feedback = useFeedback();
  const href = useRouterState({ select: (s) => s.location.href });
  const links = useMyLinks();
  const tenants = useMyTenants();
  const makeCode = useLinkCode();
  const { redeem, unlink } = useLinkCommands();
  const [code, setCode] = useState('');

  // 403 step-up-required: sign in again with the second factor and come back here.
  const stepUp = (error: unknown): boolean => {
    if (!isProblem(error, 'step-up-required')) return false;
    modal.confirm({
      title: t('account.links.stepUpTitle'),
      content: t('account.links.stepUpBody'),
      okText: t('account.links.reauthenticate'),
      onOk: () => reauthenticate(href, { acr: 'step-up' }),
    });
    return true;
  };

  const onRedeem = () =>
    redeem.mutateAsync(code).then(
      (l) => {
        setCode('');
        feedback.done(t('account.links.linked', { tenant: l.targetName ?? '' }));
      },
      (e: unknown) => {
        stepUp(e);
      },
    );

  const onUnlink = (l: IdentityLink) =>
    unlink.mutateAsync(l.id).then(
      () => feedback.done(t('account.links.unlinked')),
      (e: unknown) => {
        stepUp(e);
      },
    );

  const switchTo = (c: TenantChoice) => reauthenticate('/', { organization: c.slug ?? undefined });
  const others = (tenants.data ?? []).filter((c) => !c.current);

  return (
    <Card title={t('account.links.title')} size="small" style={cardStyle}>
      <Typography.Paragraph>{t('account.links.hint')}</Typography.Paragraph>

      {others.length > 0 ? (
        <Space wrap style={{ marginBottom: 12 }} aria-label={t('account.links.switchTitle')}>
          <Typography.Text strong>{t('account.links.switchTitle')}</Typography.Text>
          {others.map((c) => (
            <Button key={c.tenantId} size="small" icon={<SwapOutlined />} onClick={() => switchTo(c)}>
              {t('account.links.switchTo', { tenant: c.name ?? c.slug ?? '' })}
            </Button>
          ))}
        </Space>
      ) : null}

      {links.error ? <ProblemAlert error={links.error} style={{ marginBottom: 12 }} /> : null}
      {unlink.error && !isProblem(unlink.error, 'step-up-required') ? (
        <ProblemAlert error={unlink.error} style={{ marginBottom: 12 }} />
      ) : null}
      <List<IdentityLink>
        size="small"
        loading={links.isLoading}
        dataSource={links.data ?? []}
        locale={{ emptyText: t('account.links.none') }}
        style={{ marginBottom: 12 }}
        renderItem={(l) => (
          <List.Item
            actions={[
              <ConfirmButton
                key="unlink"
                size="small"
                danger
                title={t('account.links.unlinkConfirm')}
                loading={unlink.isPending && unlink.variables === l.id}
                onConfirm={() => onUnlink(l)}
              >
                {t('account.links.unlink')}
              </ConfirmButton>,
            ]}
          >
            <Space wrap size={4}>
              <Tag color="blue">{l.homeName ?? l.homeTenantId}</Tag>
              <LinkOutlined />
              <Tag color="blue">{l.targetName ?? l.targetTenantId}</Tag>
              <Typography.Text type="secondary">
                {t('account.links.since', { at: formatDateTime(l.linkedAt) })}
              </Typography.Text>
            </Space>
          </List.Item>
        )}
      />

      <Typography.Title level={5}>{t('account.links.offerTitle')}</Typography.Title>
      <Typography.Paragraph type="secondary">{t('account.links.offerHint')}</Typography.Paragraph>
      {makeCode.error ? <ProblemAlert error={makeCode.error} style={{ marginBottom: 12 }} /> : null}
      {makeCode.data ? (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <Space wrap>
              {t('account.links.yourCode')}
              <Typography.Text code copyable strong data-testid="link-code">
                {makeCode.data.code}
              </Typography.Text>
            </Space>
          }
          description={t('account.links.codeExpires', { at: formatDateTime(makeCode.data.expiresAt) })}
        />
      ) : null}
      <Button style={{ marginBottom: 16 }} loading={makeCode.isPending} onClick={() => makeCode.mutate()}>
        {t('account.links.makeCode')}
      </Button>

      <Typography.Title level={5}>{t('account.links.redeemTitle')}</Typography.Title>
      <Typography.Paragraph type="secondary">{t('account.links.redeemHint')}</Typography.Paragraph>
      {redeem.error && !isProblem(redeem.error, 'step-up-required') ? (
        <ProblemAlert error={redeem.error} style={{ marginBottom: 12 }} />
      ) : null}
      <Space.Compact style={{ maxWidth: 420, width: '100%' }}>
        <Input
          aria-label={t('account.links.codeLabel')}
          placeholder="ABCDE-FGHJK"
          value={code}
          maxLength={16}
          onChange={(e) => setCode(e.target.value)}
        />
        <Button type="primary" disabled={code.trim().length < 10} loading={redeem.isPending} onClick={onRedeem}>
          {t('account.links.link')}
        </Button>
      </Space.Compact>
    </Card>
  );
}
