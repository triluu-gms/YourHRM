/**
 * Operator console menu: entries are shown to an operator holding ANY of `roles` (operator-realm roles,
 * `shared.auth.api.PlatformOperator`); empty = every operator. Labels are keys of the `platform` namespace.
 */
export interface PlatformMenuEntry {
  key: string;
  labelKey: string;
  path?: string;
  roles?: string[];
  icon?: string;
  children?: PlatformMenuEntry[];
}

/** Operator-realm roles (backend `PlatformOperator`). Append new roles at the end. */
export const PlatformRoles = {
  LEGAL_AUTHOR: 'LEGAL_AUTHOR',
  LEGAL_APPROVER: 'LEGAL_APPROVER',
  LEGAL_PUBLISHER: 'LEGAL_PUBLISHER',
  COMMERCIAL_ADMIN: 'COMMERCIAL_ADMIN',
  PLATFORM_OPS: 'PLATFORM_OPS',
  SUPPORT_AGENT: 'SUPPORT_AGENT',
  MASTER_DATA_AUTHOR: 'MASTER_DATA_AUTHOR',
  MASTER_DATA_APPROVER: 'MASTER_DATA_APPROVER',
  SECURITY_OFFICER: 'SECURITY_OFFICER',
} as const;

/** True when an operator with `roles` may open the entry (no `roles` = every operator). */
export function platformEntryVisible(entry: PlatformMenuEntry, roles: readonly string[]): boolean {
  return !entry.roles || entry.roles.length === 0 || entry.roles.some((r) => roles.includes(r));
}

/** The menu an operator sees: entries of their roles, groups without a visible child dropped. */
export function filterPlatformMenu(entries: PlatformMenuEntry[], roles: readonly string[]): PlatformMenuEntry[] {
  const out: PlatformMenuEntry[] = [];
  for (const entry of entries) {
    if (!platformEntryVisible(entry, roles)) continue;
    if (entry.children) {
      const children = filterPlatformMenu(entry.children, roles);
      if (children.length > 0) out.push({ ...entry, children });
      else if (entry.path) out.push({ ...entry, children: undefined });
    } else {
      out.push(entry);
    }
  }
  return out;
}

/**
 * The console's menu, registered by `index.ts` (console + content entries). Kept here rather than imported by the
 * shell so that `shell.tsx` (which the areas' routes import) does not import the areas back.
 */
let registeredMenu: PlatformMenuEntry[] = [];

export function registerPlatformMenu(entries: PlatformMenuEntry[]) {
  registeredMenu = entries;
}

export function platformMenuEntries(): PlatformMenuEntry[] {
  return registeredMenu;
}
