import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { scopeRuleSummary, type GrantRequest } from './api';
import { AssignRoleDrawer, toScopeRule } from './AssignRoleDrawer';

const USER = '01900000-0000-7000-8000-0000000000a1';
const ROLE = '01900000-0000-7000-8000-0000000000b1';
const STRUCTURE = '01900000-0000-7000-8000-0000000000c1';

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const els = document.querySelectorAll(
      `.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`,
    );
    expect(els.length).toBeGreaterThan(0);
    return els[els.length - 1] as HTMLElement;
  });
  await user.click(option);
}

describe('custom-rule scope (BR-CORE-032)', () => {
  it('maps the form fields to a scope rule and summarises it', () => {
    expect(toScopeRule({ ruleCategories: ['INTERN'] })).toEqual({
      employeeCategoryCodes: ['INTERN'],
      gradeStructureId: null,
      gradeMinRank: null,
      gradeMaxRank: null,
    });
    const rule = toScopeRule({ ruleCategories: [], ruleGradeStructureId: STRUCTURE, ruleGradeMin: 1, ruleGradeMax: 3 });
    expect(rule).toEqual({ employeeCategoryCodes: null, gradeStructureId: STRUCTURE, gradeMinRank: 1, gradeMaxRank: 3 });
    const t = (k: string, o?: Record<string, unknown>) => `${k}:${JSON.stringify(o)}`;
    expect(scopeRuleSummary({ employeeCategoryCodes: ['INTERN'], gradeMaxRank: 3 }, t)).toBe(
      'assignments.ruleSummaryCategories:{"codes":"INTERN"} · assignments.ruleSummaryGrades:{"min":"…","max":3}',
    );
  });

  it('grants a role with a custom rule from the assign drawer', async () => {
    await changeLanguage('en');
    let body: GrantRequest | undefined;
    server.use(
      http.get(`${API}/core/roles`, () =>
        HttpResponse.json([{ id: ROLE, code: 'HR_VIEW', nameVi: 'Xem', nameEn: 'View', system: false, active: true }]),
      ),
      http.get(`${API}/core/employee-categories`, () =>
        HttpResponse.json([
          { id: 'c1', code: 'INTERN', nameVi: 'Thực tập', nameEn: 'Intern', flags: {}, sortOrder: 1, active: true, version: 0 },
        ]),
      ),
      http.get(`${API}/core/grade-structures`, () => HttpResponse.json([{ id: STRUCTURE, code: 'GS', name: 'Ngạch', version: 0 }])),
      http.post(`${API}/core/users/${USER}/role-assignments`, async ({ request }) => {
        body = (await request.json()) as GrantRequest;
        return HttpResponse.json({ id: 'a1', userId: USER, roleId: ROLE, roleCode: 'HR_VIEW', scopeType: 'CUSTOM_RULE', scopeIds: [] });
      }),
    );
    const user = userEvent.setup();
    renderPage(<AssignRoleDrawer userId={USER} open onClose={() => undefined} />);

    await user.click(await screen.findByRole('combobox', { name: 'Role' }));
    await pickOption('HR_VIEW – View', user);
    await user.click(screen.getByRole('combobox', { name: 'Data scope' }));
    await pickOption('Custom rule', user);

    // no condition yet: refused on the client
    await user.click(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Fill in at least one condition')).toBeInTheDocument();

    await user.click(await screen.findByRole('combobox', { name: 'Employee categories' }));
    await pickOption('INTERN – Intern', user);
    await user.click(screen.getByRole('combobox', { name: 'Grade structure' }));
    await pickOption('GS – Ngạch', user);
    await user.type(screen.getByRole('spinbutton', { name: 'Highest grade rank' }), '3');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(body).toBeDefined());
    expect(body).toMatchObject({
      roleId: ROLE,
      scopeType: 'CUSTOM_RULE',
      scopeIds: [],
      scopeRule: { employeeCategoryCodes: ['INTERN'], gradeStructureId: STRUCTURE, gradeMinRank: null, gradeMaxRank: 3 },
    });
  });
});
