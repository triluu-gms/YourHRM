import { describe, expect, it } from 'vitest';
import {
  filterMenu,
  firstPath,
  flattenMenu,
  groupByWorkspace,
  matchesQuery,
  matchPath,
  type MenuEntry,
} from './menu';

const menu: MenuEntry[] = [
  {
    key: 'g',
    labelKey: 'nav.access',
    children: [
      { key: 'u', labelKey: 'nav.users', path: '/u', permissions: ['core.user.view'] },
      { key: 'r', labelKey: 'nav.roles', path: '/r', permissions: ['core.role.view'] },
    ],
  },
  { key: 'open', labelKey: 'nav.home', path: '/' },
  { key: 'a', labelKey: 'nav.audit', path: '/a', permissions: ['core.audit.view'] },
];

describe('filterMenu', () => {
  it('keeps entries without permissions and those the user holds', () => {
    const out = filterMenu(menu, (...codes) => codes.includes('core.user.view'));
    expect(out.map((e) => e.key)).toEqual(['g', 'open']);
    expect(out[0]?.children?.map((e) => e.key)).toEqual(['u']);
  });

  it('drops a group whose children are all hidden', () => {
    const out = filterMenu(menu, () => false);
    expect(out.map((e) => e.key)).toEqual(['open']);
  });
});

const workspaced: MenuEntry[] = [
  {
    key: 'sys',
    labelKey: 'nav.access',
    children: [{ key: 'u', labelKey: 'nav.users', path: '/core/users' }],
  },
  {
    key: 'ppl',
    labelKey: 'nav.people.group',
    workspace: 'people',
    children: [
      { key: 'e', labelKey: 'nav.people.employees', path: '/people/employees' },
      { key: 'h', labelKey: 'nav.people.hire', path: '/people/employees/new' },
    ],
  },
  { key: 'mine', labelKey: 'nav.myTasks', workspace: 'me', path: '/core/workflow/tasks' },
];

describe('groupByWorkspace', () => {
  it('orders workspaces by the header order and drops empty ones', () => {
    expect(groupByWorkspace(workspaced).map((g) => [g.workspace.key, g.entries.map((e) => e.key)])).toEqual([
      ['me', ['mine']],
      ['people', ['ppl']],
      ['system', ['sys']],
    ]);
  });
});

describe('firstPath', () => {
  it('finds the first leaf depth first', () => {
    expect(firstPath(workspaced)).toBe('/core/users');
    expect(firstPath([])).toBeUndefined();
  });
});

describe('matchPath', () => {
  it('picks the longest prefix and reports its top-level entry and open groups', () => {
    const m = matchPath(workspaced, '/people/employees/new');
    expect(m?.path).toBe('/people/employees/new');
    expect(m?.top.key).toBe('ppl');
    expect(m?.parents).toEqual(['ppl']);
    expect(matchPath(workspaced, '/people/employees/123')?.path).toBe('/people/employees');
    expect(matchPath(workspaced, '/nowhere')).toBeUndefined();
  });
});

describe('flattenMenu', () => {
  it('lists leaves with their workspace and group trail', () => {
    expect(flattenMenu(workspaced)).toEqual([
      { path: '/core/users', labelKey: 'nav.users', workspace: 'system', trail: ['nav.access'] },
      {
        path: '/people/employees',
        labelKey: 'nav.people.employees',
        workspace: 'people',
        trail: ['nav.people.group'],
      },
      {
        path: '/people/employees/new',
        labelKey: 'nav.people.hire',
        workspace: 'people',
        trail: ['nav.people.group'],
      },
      { path: '/core/workflow/tasks', labelKey: 'nav.myTasks', workspace: 'me', trail: [] },
    ]);
  });
});

describe('matchesQuery', () => {
  it('ignores accents, case and word order', () => {
    expect(matchesQuery('Nhân sự › Hợp đồng sắp hết hạn', 'hop dong')).toBe(true);
    expect(matchesQuery('Nhân sự › Hợp đồng sắp hết hạn', 'HẠN nhan')).toBe(true);
    expect(matchesQuery('Đăng ký người phụ thuộc', 'dang ky')).toBe(true);
    expect(matchesQuery('Pháp nhân', 'phep')).toBe(false);
    expect(matchesQuery('Pháp nhân', '  ')).toBe(true);
  });
});
