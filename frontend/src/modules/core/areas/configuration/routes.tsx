import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { SettingsPage } from './SettingsPage';
import { SequencesPage } from './SequencesPage';
import { CodeListsPage } from './CodeListsPage';
import { CustomFieldsPage } from './CustomFieldsPage';
import { ConfigTransferPage } from './ConfigTransferPage';

/** Settings (BR-CORE-084) and numbering (BR-CORE-085). Paths are linked from `menu.ts`; keep them. */
export const settingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/settings',
  beforeLoad: requirePermission(P.SETTING_VIEW),
  component: SettingsPage,
});
export const sequencesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/sequences',
  beforeLoad: requirePermission(P.SEQUENCE_VIEW),
  component: SequencesPage,
});

// Dev3 core-p2: company code lists (BR-CORE-083), custom fields (BR-CORE-086), configuration transfer (NFR-CORE-013).
export const codeListsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/code-lists',
  beforeLoad: requirePermission(P.CODE_LIST_MANAGE),
  component: CodeListsPage,
});
export const customFieldsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/custom-fields',
  beforeLoad: requirePermission(P.CUSTOM_FIELD_VIEW),
  component: CustomFieldsPage,
});
export const configTransferRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/config-transfer',
  beforeLoad: requirePermission(P.CONFIG_EXPORT),
  component: ConfigTransferPage,
});

export const configurationRoutes = [settingsRoute, sequencesRoute, codeListsRoute, customFieldsRoute, configTransferRoute];
