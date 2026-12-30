import { createContext, useContext, type ComponentType, type ReactNode } from 'react';
import type { MenuEntry } from './menu';
import type { FormDefinition } from '@/shared/components/FormLayout';

/**
 * What a module plugs into the shell (ADR-0013 §3 "shell registry"): menu entries and header widgets
 * (notification bell, task counter…). The app composes one registry from all modules; shared code only
 * reads it, so `shared` never imports a module.
 */
export interface ShellRegistry {
  menu: MenuEntry[];
  headerWidgets: ComponentType[];
  /**
   * The tenant's brand in the header, in place of the tenant name (Core: the company logo). It renders `fallback`
   * (the tenant name) while there is nothing to show; `compact` on narrow screens.
   */
  brand?: ComponentType<{ tenantName: string; compact: boolean; fallback: ReactNode }>;
  /**
   * White-label (BR-SAAS-029, SaaS): the product name / logo at the top of the side menu in place of "YourHRM"
   * (`collapsed`: the narrow menu), and the tenant's primary colour. Both fall back to the YourHRM look.
   */
  productBrand?: ComponentType<{ collapsed: boolean; fallback: ReactNode }>;
  /** Hook returning the tenant's primary colour (`#rrggbb`) or undefined; called once per render of the shell. */
  useBrandColor?: () => string | undefined;
  /** Forms a module lets the tenant admin customise (BR-SAAS-028), listed in the SaaS form editor. */
  customizableForms?: FormDefinition[];
  /** Route of the home page after login. */
  homePath: string;
  /**
   * Extra content a module shows for a record of its own in Core's approval screens (task drawer, request detail),
   * keyed by the workflow subject type, e.g. `att.leave_request` → the leave request's attached files (ATT-061).
   * Renders nothing when the user may not see it.
   */
  workflowSubjectPanels?: Record<string, ComponentType<{ subjectId: string }>>;
  /**
   * Statements the tenant admin must tick before a BOOL setting of the module is switched on in Core's settings
   * screen, keyed by setting key (P2C2-INTEGRATE, REC-P2C-07: `rec.cv_parser_cross_border_opt_in`). The change
   * itself stays audited by Core's settings service.
   */
  settingEnableConfirmations?: Record<string, SettingEnableConfirmation>;
}

/** What a module asks the admin to confirm before enabling one of its settings: i18n keys of namespace `ns`. */
export interface SettingEnableConfirmation {
  ns: string;
  titleKey: string;
  statementKeys: string[];
}

const ShellRegistryContext = createContext<ShellRegistry>({ menu: [], headerWidgets: [], homePath: '/' });

export function ShellRegistryProvider({ registry, children }: { registry: ShellRegistry; children: ReactNode }) {
  return <ShellRegistryContext.Provider value={registry}>{children}</ShellRegistryContext.Provider>;
}

export function useShellRegistry() {
  return useContext(ShellRegistryContext);
}

export function mergeRegistries(parts: Partial<ShellRegistry>[]): ShellRegistry {
  return {
    menu: parts.flatMap((p) => p.menu ?? []),
    headerWidgets: parts.flatMap((p) => p.headerWidgets ?? []),
    homePath: parts.find((p) => p.homePath)?.homePath ?? '/',
    brand: parts.find((p) => p.brand)?.brand,
    productBrand: parts.find((p) => p.productBrand)?.productBrand,
    useBrandColor: parts.find((p) => p.useBrandColor)?.useBrandColor,
    customizableForms: parts.flatMap((p) => p.customizableForms ?? []),
    workflowSubjectPanels: Object.assign({}, ...parts.map((p) => p.workflowSubjectPanels ?? {})),
    settingEnableConfirmations: Object.assign({}, ...parts.map((p) => p.settingEnableConfirmations ?? {})),
  };
}

/** The module's panel for a workflow subject, if one is registered (see {@link ShellRegistry.workflowSubjectPanels}). */
export function WorkflowSubjectPanel({ subjectType, subjectId }: { subjectType?: string | null; subjectId?: string | null }) {
  const registry = useShellRegistry();
  const Panel = subjectType ? registry.workflowSubjectPanels?.[subjectType] : undefined;
  return Panel && subjectId ? <Panel subjectId={subjectId} /> : null;
}
