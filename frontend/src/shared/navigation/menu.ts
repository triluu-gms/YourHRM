/**
 * Menu registry (architecture-overview §11.1): each module contributes a tree of entries; the shell filters
 * them with the user's effective permissions (`/me`) and renders what is left.
 *
 * Top-level entries belong to a workspace (the header tabs: "My work", "People", "Attendance", …). The sider
 * shows only the groups of the active workspace, so it stays short however many modules are installed.
 */
export interface MenuEntry {
  key: string;
  /** i18n key in the `common` namespace, e.g. `nav.users`. */
  labelKey: string;
  /** Route path; omitted for a group. */
  path?: string;
  /** Visible when the user holds ANY of these permission codes; empty = everyone. */
  permissions?: string[];
  icon?: string;
  children?: MenuEntry[];
  /** Top-level entries only: the workspace (header tab) the entry is shown under. Defaults to `system`. */
  workspace?: WorkspaceKey;
}

/** The header tabs, in display order. Modules place their top-level entries in one of them. */
export const WORKSPACES = [
  { key: 'me', labelKey: 'nav.workspace.me', icon: 'user' },
  { key: 'people', labelKey: 'nav.workspace.people', icon: 'team' },
  { key: 'attendance', labelKey: 'nav.workspace.attendance', icon: 'clock' },
  { key: 'payroll', labelKey: 'nav.workspace.payroll', icon: 'wallet' },
  { key: 'recruitment', labelKey: 'nav.workspace.recruitment', icon: 'solution' },
  { key: 'organization', labelKey: 'nav.workspace.organization', icon: 'apartment' },
  { key: 'system', labelKey: 'nav.workspace.system', icon: 'setting' },
] as const;

export type WorkspaceKey = (typeof WORKSPACES)[number]['key'];
export type Workspace = (typeof WORKSPACES)[number];

const DEFAULT_WORKSPACE: WorkspaceKey = 'system';

export function filterMenu(entries: MenuEntry[], can: (...codes: string[]) => boolean): MenuEntry[] {
  return entries
    .map((entry) => {
      const children = entry.children ? filterMenu(entry.children, can) : undefined;
      const allowed = !entry.permissions || entry.permissions.length === 0 || can(...entry.permissions);
      if (children) return children.length > 0 ? { ...entry, children } : null;
      return allowed ? entry : null;
    })
    .filter((e): e is MenuEntry => e !== null);
}

export function workspaceOf(entry: MenuEntry): WorkspaceKey {
  return entry.workspace ?? DEFAULT_WORKSPACE;
}

/** Workspaces that have at least one entry, in display order, each with its entries. */
export function groupByWorkspace(entries: MenuEntry[]): { workspace: Workspace; entries: MenuEntry[] }[] {
  return WORKSPACES.map((workspace) => ({
    workspace,
    entries: entries.filter((e) => workspaceOf(e) === workspace.key),
  })).filter((g) => g.entries.length > 0);
}

/** First route path in the tree (depth first), i.e. where clicking a workspace tab lands. */
export function firstPath(entries: MenuEntry[]): string | undefined {
  for (const e of entries) {
    const p = e.path ?? (e.children ? firstPath(e.children) : undefined);
    if (p) return p;
  }
  return undefined;
}

/** Longest registered path that equals or prefixes `pathname`, with the top-level entry it sits under. */
export function matchPath(
  entries: MenuEntry[],
  pathname: string,
): { path: string; top: MenuEntry; parents: string[] } | undefined {
  let best: { path: string; top: MenuEntry; parents: string[] } | undefined;
  const walk = (es: MenuEntry[], top: MenuEntry | undefined, parents: string[]) => {
    for (const e of es) {
      const root = top ?? e;
      if (
        e.path &&
        (pathname === e.path || pathname.startsWith(e.path + '/')) &&
        (!best || e.path.length > best.path.length)
      ) {
        best = { path: e.path, top: root, parents };
      }
      if (e.children) walk(e.children, root, [...parents, e.key]);
    }
  };
  walk(entries, undefined, []);
  return best;
}

export interface MenuLeaf {
  path: string;
  labelKey: string;
  workspace: WorkspaceKey;
  /** Label keys of the groups above the leaf, outermost first. */
  trail: string[];
}

/** Every routable entry of the tree, in menu order, with its workspace and group trail. */
export function flattenMenu(entries: MenuEntry[]): MenuLeaf[] {
  const out: MenuLeaf[] = [];
  const walk = (es: MenuEntry[], workspace: WorkspaceKey | undefined, trail: string[]) => {
    for (const e of es) {
      const ws = workspace ?? workspaceOf(e);
      if (e.path) out.push({ path: e.path, labelKey: e.labelKey, workspace: ws, trail });
      if (e.children) walk(e.children, ws, [...trail, e.labelKey]);
    }
  };
  walk(entries, undefined, []);
  return out;
}

/** Lower-case, accent-free form for matching Vietnamese text typed with or without diacritics. */
export function foldText(text: string): string {
  return text.normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/đ/g, 'd').replace(/Đ/g, 'd').toLowerCase();
}

/** True when every whitespace-separated word of `query` occurs in `text`, ignoring case and accents. */
export function matchesQuery(text: string, query: string): boolean {
  const hay = foldText(text);
  return foldText(query)
    .split(/\s+/)
    .filter(Boolean)
    .every((word) => hay.includes(word));
}
