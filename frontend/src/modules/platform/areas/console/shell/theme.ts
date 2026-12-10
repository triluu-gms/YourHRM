import type { ThemeConfig } from 'antd';

/**
 * Operator console theme (US-SAAS-013): purple accents, a near-black aubergine sider and an amber warning band, so an
 * operator never mistakes a back-office screen for a tenant one (the tenant shell is blue on navy).
 */
export const OPERATOR_COLOURS = {
  primary: '#7c3aed',
  sider: '#1c0f2e',
  siderSub: '#150a24',
  siderHover: '#2e1a4a',
  band: '#f59e0b',
  bandText: '#1c0f2e',
  layout: '#f5f3fa',
} as const;

export const operatorTheme: ThemeConfig = {
  cssVar: { key: 'yhrm-ops' },
  token: {
    colorPrimary: OPERATOR_COLOURS.primary,
    colorInfo: OPERATOR_COLOURS.primary,
    colorLink: OPERATOR_COLOURS.primary,
    colorBgLayout: OPERATOR_COLOURS.layout,
  },
  components: {
    Layout: { headerBg: '#ffffff', siderBg: OPERATOR_COLOURS.sider, headerHeight: 56, headerPadding: '0 16px' },
    Menu: {
      darkItemBg: OPERATOR_COLOURS.sider,
      darkSubMenuItemBg: OPERATOR_COLOURS.siderSub,
      darkItemSelectedBg: OPERATOR_COLOURS.primary,
      darkItemHoverBg: OPERATOR_COLOURS.siderHover,
    },
  },
};
