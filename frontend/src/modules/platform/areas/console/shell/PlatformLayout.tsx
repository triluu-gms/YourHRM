import { Suspense, useEffect, useMemo, useState } from 'react';
import { ConfigProvider, Dropdown, Grid, Layout, Menu, Space, Spin, Tag, Tooltip, Typography } from 'antd';
import {
  AppstoreOutlined,
  AuditOutlined,
  BankOutlined,
  CloudServerOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  FileProtectOutlined,
  GlobalOutlined,
  LogoutOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  NotificationOutlined,
  SafetyCertificateOutlined,
  SettingOutlined,
  TeamOutlined,
  ToolOutlined,
  TranslationOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { Link, Outlet, useLocation, useNavigate } from '@tanstack/react-router';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { ItemType } from 'antd/es/menu/interface';
import { changeLanguage, rememberLanguage, toUiLanguage, type UiLanguage } from '@/shared/i18n';
import { ErrorBoundary } from '@/shared/components';
import { PLATFORM_NS } from '../../../i18n';
import { filterPlatformMenu, platformMenuEntries, type PlatformMenuEntry } from '../../../menu';
import { onPlatformUnauthenticated, platformLogout, platformSessionKey, usePlatformOperator } from '../session';
import { OPERATOR_COLOURS, operatorTheme } from './theme';

const ICONS: Record<string, React.ReactNode> = {
  dashboard: <DashboardOutlined />,
  team: <TeamOutlined />,
  bank: <BankOutlined />,
  cloud: <CloudServerOutlined />,
  tool: <ToolOutlined />,
  setting: <SettingOutlined />,
  notification: <NotificationOutlined />,
  translation: <TranslationOutlined />,
  audit: <AuditOutlined />,
  safety: <SafetyCertificateOutlined />,
  database: <DatabaseOutlined />,
  file: <FileProtectOutlined />,
  app: <AppstoreOutlined />,
  user: <UserOutlined />,
};

function toItems(entries: PlatformMenuEntry[], t: (k: string) => string): ItemType[] {
  return entries.map((e) => ({
    key: e.children ? e.key : (e.path ?? e.key),
    icon: e.icon ? ICONS[e.icon] : undefined,
    label: e.path && !e.children ? <Link to={e.path}>{t(e.labelKey)}</Link> : t(e.labelKey),
    children: e.children ? toItems(e.children, t) : undefined,
  }));
}

/** The menu entry whose path is the longest prefix of the current path, with its parent group keys. */
function matchEntry(entries: PlatformMenuEntry[], pathname: string, parents: string[] = []): { path: string; parents: string[] } | null {
  let best: { path: string; parents: string[] } | null = null;
  for (const e of entries) {
    if (e.path && !e.children && (pathname === e.path || pathname.startsWith(`${e.path}/`))) {
      if (!best || e.path.length > best.path.length) best = { path: e.path, parents };
    }
    if (e.children) {
      const inner = matchEntry(e.children, pathname, [...parents, e.key]);
      if (inner && (!best || inner.path.length > best.path.length)) best = inner;
    }
  }
  return best;
}

/**
 * Operator console layout (BR-SAAS-032, US-SAAS-013): its own theme and warning band, the operator's name and roles
 * from the BFF session (no `/me`), and the menu filtered by the operator's realm roles.
 */
export function PlatformLayout() {
  const { t, i18n } = useTranslation(PLATFORM_NS);
  const operator = usePlatformOperator();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const location = useLocation();
  const screens = Grid.useBreakpoint();
  const [collapsed, setCollapsed] = useState(false);
  const isMobile = !screens.lg;

  const visible = useMemo(() => filterPlatformMenu(platformMenuEntries(), operator.roles), [operator.roles]);
  const items = useMemo(() => toItems(visible, t), [visible, t]);
  const match = useMemo(() => matchEntry(visible, location.pathname), [visible, location.pathname]);
  const [openKeys, setOpenKeys] = useState<string[]>(() => visible.filter((e) => e.children).map((e) => e.key));

  useEffect(
    () =>
      onPlatformUnauthenticated(() => {
        queryClient.removeQueries({ queryKey: platformSessionKey });
        void navigate({
          to: '/platform/login',
          search: { redirect: location.href, reason: 'unauthenticated' },
        });
      }),
    [navigate, queryClient, location.href],
  );

  const lang = toUiLanguage(i18n.language);
  const onLanguage = (next: UiLanguage) => {
    rememberLanguage(next);
    void changeLanguage(next);
  };
  const onLogout = async () => {
    await platformLogout();
    queryClient.removeQueries({ queryKey: ['platform'] });
    void navigate({ to: '/platform/login', replace: true });
  };

  const displayName = operator.name || operator.username || '';
  const roleLabels = operator.roles
    .filter((r) => i18n.exists(`roles.${r}`, { ns: PLATFORM_NS }))
    .map((r) => ({ code: r, label: t(`roles.${r}`) }));

  return (
    <ConfigProvider theme={operatorTheme}>
      <Layout style={{ minHeight: '100vh' }} data-shell="platform">
        <Layout.Sider
          theme="dark"
          collapsible
          collapsed={collapsed}
          onCollapse={setCollapsed}
          breakpoint="lg"
          collapsedWidth={isMobile ? 0 : 64}
          width={248}
          trigger={null}
          style={{ position: 'sticky', top: 0, height: '100vh', overflow: 'auto' }}
        >
          <div
            style={{
              height: 56,
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              padding: '0 16px',
              color: '#fff',
              fontWeight: 700,
              fontSize: 16,
              borderBottom: `3px solid ${OPERATOR_COLOURS.band}`,
            }}
          >
            <SafetyCertificateOutlined style={{ color: OPERATOR_COLOURS.band }} />
            {collapsed ? null : (
              <Link to="/platform" style={{ color: 'inherit' }}>
                {t('shell.brand')}
              </Link>
            )}
          </div>
          <Menu
            theme="dark"
            mode="inline"
            aria-label={t('shell.menu')}
            items={items}
            selectedKeys={match ? [match.path] : []}
            openKeys={collapsed ? undefined : openKeys}
            onOpenChange={setOpenKeys}
          />
        </Layout.Sider>
        <Layout>
          <div
            role="note"
            style={{
              background: OPERATOR_COLOURS.band,
              color: OPERATOR_COLOURS.bandText,
              fontSize: 12,
              fontWeight: 600,
              padding: '4px 16px',
              letterSpacing: 0.4,
            }}
          >
            {t('shell.badge')} · {t('shell.banner')}
          </div>
          <Layout.Header
            style={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 12,
              borderBottom: `2px solid ${OPERATOR_COLOURS.primary}`,
              position: 'sticky',
              top: 0,
              zIndex: 10,
            }}
          >
            <span
              role="button"
              aria-label={t('shell.toggleMenu')}
              style={{ fontSize: 18, cursor: 'pointer' }}
              onClick={() => setCollapsed((c) => !c)}
            >
              {collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
            </span>
            <Space size="middle" style={{ flex: 'none' }} wrap>
              {!isMobile ? (
                <Space size={4} wrap aria-label={t('shell.roles')}>
                  {roleLabels.length === 0 ? (
                    <Tag>{t('shell.noRoles')}</Tag>
                  ) : (
                    roleLabels.map((r) => (
                      <Tooltip key={r.code} title={r.code}>
                        <Tag color="purple">{r.label}</Tag>
                      </Tooltip>
                    ))
                  )}
                </Space>
              ) : null}
              <Dropdown
                menu={{
                  selectedKeys: [lang],
                  items: [
                    { key: 'vi', label: t('shell.vietnamese'), onClick: () => onLanguage('vi') },
                    { key: 'en', label: t('shell.english'), onClick: () => onLanguage('en') },
                  ],
                }}
              >
                <span style={{ cursor: 'pointer' }} aria-label={t('shell.language')}>
                  <GlobalOutlined /> {lang.toUpperCase()}
                </span>
              </Dropdown>
              <Dropdown
                menu={{
                  items: [
                    {
                      key: 'logout',
                      icon: <LogoutOutlined />,
                      label: t('shell.signOut'),
                      onClick: () => void onLogout(),
                    },
                  ],
                }}
              >
                <Space style={{ cursor: 'pointer' }}>
                  <UserOutlined />
                  <Typography.Text strong data-testid="operator-name">
                    {displayName}
                  </Typography.Text>
                </Space>
              </Dropdown>
            </Space>
          </Layout.Header>
          <Layout.Content style={{ padding: isMobile ? 12 : 24 }}>
            <ErrorBoundary>
              <Suspense fallback={<Spin style={{ display: 'block', marginTop: 80 }} />}>
                <Outlet />
              </Suspense>
            </ErrorBoundary>
          </Layout.Content>
        </Layout>
      </Layout>
    </ConfigProvider>
  );
}
