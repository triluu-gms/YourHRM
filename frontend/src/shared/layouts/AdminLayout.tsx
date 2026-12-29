import { Suspense, useEffect, useMemo, useState } from 'react';
import { Avatar, ConfigProvider, Dropdown, Grid, Layout, Menu, Space, Spin, Typography } from 'antd';
import {
  ApartmentOutlined,
  AuditOutlined,
  BankOutlined,
  BellOutlined,
  BarChartOutlined,
  CalendarOutlined,
  ClockCircleOutlined,
  LockOutlined,
  ThunderboltOutlined,
  CheckSquareOutlined,
  FileTextOutlined,
  GlobalOutlined,
  IdcardOutlined,
  ImportOutlined,
  LogoutOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  SafetyCertificateOutlined,
  SettingOutlined,
  SolutionOutlined,
  TeamOutlined,
  UserOutlined,
  WalletOutlined,
} from '@ant-design/icons';
import { Link, Outlet, useLocation, useNavigate } from '@tanstack/react-router';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { ItemType } from 'antd/es/menu/interface';
import { bffLogout, hasPermission, meQueryOptions, saveMyLocale, useMe } from '@/shared/auth';
import { changeLanguage, rememberLanguage, toLocale, toUiLanguage, type UiLanguage } from '@/shared/i18n';
import {
  filterMenu,
  firstPath,
  groupByWorkspace,
  matchPath,
  useShellRegistry,
  workspaceOf,
  type MenuEntry,
  type WorkspaceKey,
} from '@/shared/navigation';
import { ErrorBoundary } from '@/shared/components/ErrorBoundary';
import { BrowserSupportNotice } from '@/shared/components/BrowserSupportNotice';
import { SupportSessionBanner } from '@/shared/components/SupportSessionBanner';
import { QuickSearch } from './QuickSearch';

/** No white-label colour (the registry has no SaaS part, e.g. in tests). */
const useNoBrandColor = (): string | undefined => undefined;

const ICONS: Record<string, React.ReactNode> = {
  bank: <BankOutlined />,
  apartment: <ApartmentOutlined />,
  team: <TeamOutlined />,
  safety: <SafetyCertificateOutlined />,
  check: <CheckSquareOutlined />,
  bell: <BellOutlined />,
  file: <FileTextOutlined />,
  import: <ImportOutlined />,
  setting: <SettingOutlined />,
  audit: <AuditOutlined />,
  global: <GlobalOutlined />,
  user: <UserOutlined />,
  idcard: <IdcardOutlined />,
  solution: <SolutionOutlined />,
  chart: <BarChartOutlined />,
  clock: <ClockCircleOutlined />,
  calendar: <CalendarOutlined />,
  thunderbolt: <ThunderboltOutlined />,
  lock: <LockOutlined />,
  wallet: <WalletOutlined />,
};

const WORKSPACE_STORAGE_KEY = 'yhrm.workspace';

function toItems(entries: MenuEntry[], t: (k: string) => string): ItemType[] {
  return entries.map((e) => ({
    key: e.path ?? e.key,
    icon: e.icon ? ICONS[e.icon] : undefined,
    label: e.path ? <Link to={e.path}>{t(e.labelKey)}</Link> : t(e.labelKey),
    children: e.children ? toItems(e.children, t) : undefined,
  }));
}

/** Admin web shell: sider menu filtered by permissions, header with tenant, widgets, language and user. */
export function AdminLayout() {
  const { t, i18n } = useTranslation();
  const me = useMe();
  const registry = useShellRegistry();
  const useBrandColor = registry.useBrandColor ?? useNoBrandColor;
  const brandColor = useBrandColor();
  const brandTheme = useMemo(
    () =>
      brandColor
        ? {
            token: { colorPrimary: brandColor, colorInfo: brandColor, colorLink: brandColor },
            components: { Menu: { darkItemSelectedBg: brandColor } },
          }
        : undefined,
    [brandColor],
  );
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const location = useLocation();
  const screens = Grid.useBreakpoint();
  const [collapsed, setCollapsed] = useState(false);

  const visible = useMemo(
    () => filterMenu(registry.menu, (...codes) => hasPermission(me, ...codes)),
    [registry.menu, me],
  );
  const workspaces = useMemo(() => groupByWorkspace(visible), [visible]);
  const match = useMemo(() => matchPath(visible, location.pathname), [visible, location.pathname]);

  // Active workspace: the one holding the current route; on pages outside the menu (home, profile) the last one used.
  const [lastWorkspace, setLastWorkspace] = useState<WorkspaceKey | null>(
    () => localStorage.getItem(WORKSPACE_STORAGE_KEY) as WorkspaceKey | null,
  );
  const routeWorkspace = match ? workspaceOf(match.top) : null;
  const activeKey =
    [routeWorkspace, lastWorkspace].find((k) => k && workspaces.some((w) => w.workspace.key === k)) ??
    workspaces[0]?.workspace.key;
  const active = workspaces.find((w) => w.workspace.key === activeKey);
  if (routeWorkspace && routeWorkspace !== lastWorkspace) setLastWorkspace(routeWorkspace);
  useEffect(() => {
    if (lastWorkspace) localStorage.setItem(WORKSPACE_STORAGE_KEY, lastWorkspace);
  }, [lastWorkspace]);

  const items = useMemo(() => toItems(active?.entries ?? [], t), [active, t]);
  const selectedKeys = match ? [match.path] : [];

  // Accordion: one group open at a time, following the route.
  const [openKeys, setOpenKeys] = useState<string[]>(match?.parents ?? []);
  const matchParents = match?.parents.join('/') ?? '';
  const [openedFor, setOpenedFor] = useState(matchParents);
  if (matchParents !== openedFor) {
    setOpenedFor(matchParents);
    if (matchParents) setOpenKeys(matchParents.split('/'));
  }
  const onOpenChange = (keys: string[]) => {
    const opened = keys.find((k) => !openKeys.includes(k));
    setOpenKeys(opened ? [opened] : keys);
  };

  const workspaceItems: ItemType[] = workspaces.map(({ workspace }) => ({
    key: workspace.key,
    icon: ICONS[workspace.icon],
    label: t(workspace.labelKey),
  }));
  const onWorkspace = (key: string) => {
    const target = workspaces.find((w) => w.workspace.key === key);
    const path = target && firstPath(target.entries);
    setLastWorkspace(key as WorkspaceKey);
    if (path) void navigate({ to: path });
  };

  const lang = toUiLanguage(i18n.language);
  // The choice is kept on this browser at once and on the user account (FE-BUG-017), so a reload or the next sign-in
  // keeps it. Saving is best effort: the local choice still applies when it fails.
  const onLanguage = (next: UiLanguage) => {
    rememberLanguage(next);
    void changeLanguage(next);
    saveMyLocale(toLocale(next))
      .then((updated) => queryClient.setQueryData(meQueryOptions().queryKey, updated))
      .catch(() => undefined);
  };
  const onLogout = async () => {
    await bffLogout();
    rememberLanguage(null);
    queryClient.clear();
    void navigate({ to: '/login', replace: true });
  };

  const isMobile = !screens.lg;
  const tenantName = me.tenant.name ?? me.tenant.slug ?? '';
  const tenantLabel = (
    <Typography.Text strong ellipsis style={{ maxWidth: isMobile ? 120 : 200 }}>
      {tenantName}
    </Typography.Text>
  );

  return (
    <ConfigProvider theme={brandTheme}>
      <Layout style={{ minHeight: '100vh' }}>
        <Layout.Sider
          theme="dark"
          collapsible
          collapsed={collapsed}
          onCollapse={setCollapsed}
          breakpoint="lg"
          collapsedWidth={isMobile ? 0 : 64}
          width={240}
          trigger={null}
          style={{ position: 'sticky', top: 0, height: '100vh', overflow: 'auto' }}
        >
          <div
            style={{
              height: 56,
              display: 'flex',
              alignItems: 'center',
              padding: '0 16px',
              color: '#fff',
              fontWeight: 700,
              fontSize: 18,
              letterSpacing: 0.5,
            }}
          >
            <Link to={registry.homePath} style={{ color: 'inherit' }}>
              {registry.productBrand ? (
                <ErrorBoundary compact>
                  <registry.productBrand collapsed={collapsed} fallback={collapsed ? 'Y' : t('app.name')} />
                </ErrorBoundary>
              ) : collapsed ? (
                'Y'
              ) : (
                t('app.name')
              )}
            </Link>
          </div>
          {active && !collapsed ? (
            <div
              style={{
                padding: '8px 24px 4px',
                color: 'rgba(255,255,255,0.45)',
                fontSize: 12,
                textTransform: 'uppercase',
                letterSpacing: 0.6,
              }}
            >
              {t(active.workspace.labelKey)}
            </div>
          ) : null}
          <Menu
            theme="dark"
            mode="inline"
            items={items}
            selectedKeys={selectedKeys}
            openKeys={collapsed ? undefined : openKeys}
            onOpenChange={onOpenChange}
          />
        </Layout.Sider>
        <Layout>
          <Layout.Header
            style={{
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              borderBottom: '1px solid #d0d7de',
              position: 'sticky',
              top: 0,
              zIndex: 10,
            }}
          >
            <Space style={{ flex: 1, minWidth: 0 }}>
              <span
                role="button"
                aria-label="toggle menu"
                style={{ fontSize: 18, cursor: 'pointer' }}
                onClick={() => setCollapsed((c) => !c)}
              >
                {collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
              </span>
              {registry.brand ? (
                <ErrorBoundary compact>
                  <registry.brand tenantName={tenantName} compact={isMobile} fallback={tenantLabel} />
                </ErrorBoundary>
              ) : (
                tenantLabel
              )}
            </Space>
            <Menu
              mode="horizontal"
              aria-label={t('nav.workspaces')}
              items={workspaceItems}
              selectedKeys={activeKey ? [activeKey] : []}
              onClick={({ key }) => onWorkspace(key)}
              style={{
                flex: 2,
                minWidth: 0,
                borderBottom: 'none',
                lineHeight: '62px',
                background: 'transparent',
              }}
            />
            <Space size="middle" style={{ flex: 'none' }}>
              <QuickSearch entries={visible} compact={isMobile} />
              {registry.headerWidgets.map((Widget, i) => (
                <ErrorBoundary key={i} compact>
                  <Widget />
                </ErrorBoundary>
              ))}
              <Dropdown
                menu={{
                  selectedKeys: [lang],
                  items: [
                    { key: 'vi', label: t('common.vietnamese'), onClick: () => onLanguage('vi') },
                    { key: 'en', label: t('common.english'), onClick: () => onLanguage('en') },
                  ],
                }}
              >
                <span style={{ cursor: 'pointer' }} aria-label={t('common.language')}>
                  <GlobalOutlined /> {lang.toUpperCase()}
                </span>
              </Dropdown>
              <Dropdown
                menu={{
                  items: [
                    {
                      key: 'profile',
                      icon: <UserOutlined />,
                      label: <Link to="/core/me">{t('nav.profile')}</Link>,
                    },
                    { type: 'divider' },
                    {
                      key: 'logout',
                      icon: <LogoutOutlined />,
                      label: t('action.signOut'),
                      onClick: () => void onLogout(),
                    },
                  ],
                }}
              >
                <Space style={{ cursor: 'pointer' }}>
                  <Avatar size="small" icon={<UserOutlined />} />
                  {!isMobile ? <span>{me.user.login}</span> : null}
                </Space>
              </Dropdown>
            </Space>
          </Layout.Header>
          <Layout.Content style={{ padding: isMobile ? 12 : 24 }}>
            <BrowserSupportNotice style={{ marginBottom: 16 }} />
            <SupportSessionBanner />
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
