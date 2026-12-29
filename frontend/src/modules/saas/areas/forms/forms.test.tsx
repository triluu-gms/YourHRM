import { beforeEach, describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage, registerNamespace } from '@/shared/i18n';
import type { Me } from '@/shared/auth';
import type { FormDefinition } from '@/shared/components';
import { SaasPermissions as P } from '../../permissions';
import { meSaas } from '../golive/testSupport';
import type { FormView } from './api';
import { FormLayoutsPage, layoutOf, rowsFor } from './FormLayoutsPage';
import './i18n';

registerNamespace('test-forms', {
  vi: { name: 'Biểu mẫu thử', a: 'Trường A', b: 'Trường B', c: 'Trường C' },
  en: { name: 'Test form', a: 'Field A', b: 'Field B', c: 'Field C' },
});

const def: FormDefinition = {
  key: 'test.form',
  ns: 'test-forms',
  titleKey: 'name',
  fields: [
    { key: 'a', labelKey: 'a', locked: true },
    { key: 'b', labelKey: 'b' },
    { key: 'c', labelKey: 'c' },
  ],
};

const asMe = (me: Me) => http.get(`${API}/core/me`, () => HttpResponse.json(me));
const published: FormView = {
  formKey: 'test.form',
  published: {
    formKey: 'test.form',
    version: 2,
    status: 'PUBLISHED',
    layout: { fields: [{ key: 'c' }, { key: 'a' }, { key: 'b', hidden: true }] },
    createdAt: '2026-12-21T01:00:00Z',
    publishedAt: '2026-12-21T01:00:00Z',
  },
  draft: null,
  versions: [
    {
      formKey: 'test.form',
      version: 2,
      status: 'PUBLISHED',
      layout: { fields: [{ key: 'c' }, { key: 'a' }, { key: 'b', hidden: true }] },
      createdAt: '2026-12-21T01:00:00Z',
      publishedAt: '2026-12-21T01:00:00Z',
    },
    { formKey: 'test.form', version: 1, status: 'SUPERSEDED', layout: {}, createdAt: '2026-12-20T01:00:00Z', publishedAt: '2026-12-20T01:00:00Z' },
  ],
};

beforeEach(async () => {
  server.use(
    asMe(meSaas(P.FORM_LAYOUT_VIEW, P.FORM_LAYOUT_UPDATE)),
    http.get(`${API}/saas/form-layouts`, () => HttpResponse.json([{ formKey: 'test.form', published: 2, versions: 2, lastChange: '2026-12-21T01:00:00Z' }])),
    http.get(`${API}/saas/form-layouts/test.form`, () => HttpResponse.json(published)),
  );
  await changeLanguage('en');
});

describe('rowsFor / layoutOf', () => {
  it('keeps the layout order, appends unknown fields and never hides a locked one', () => {
    const rows = rowsFor(def, { fields: [{ key: 'c', labelVi: 'C mới' }, { key: 'a', hidden: true }] });
    expect(rows.map((r) => r.key)).toEqual(['c', 'a', 'b']);
    expect(rows[1]!.hidden).toBe(false);
    expect(layoutOf(rows)).toEqual({ fields: [{ key: 'c', labelVi: 'C mới' }, { key: 'a' }, { key: 'b' }] });
  });
});

describe('FormLayoutsPage', () => {
  it('edits the published layout into a draft and reverts to an older version', async () => {
    let saved: unknown = null;
    let reverted = false;
    server.use(
      http.put(`${API}/saas/form-layouts/test.form/draft`, async ({ request }) => {
        saved = await request.json();
        return HttpResponse.json(published);
      }),
      http.post(`${API}/saas/form-layouts/test.form/versions/1/revert`, () => {
        reverted = true;
        return HttpResponse.json(published);
      }),
    );
    const user = userEvent.setup();
    renderPage(<FormLayoutsPage />, { registry: { customizableForms: [def] } });
    expect((await screen.findAllByText('Test form')).length).toBeGreaterThan(0);
    expect(await screen.findByText('In use v2', {}, { timeout: 5000 })).toBeInTheDocument();
    // the locked field cannot be hidden; b is hidden in v2
    await waitFor(() => expect(screen.getByLabelText('Hidden b')).toBeChecked(), { timeout: 5000 });
    expect(screen.getByLabelText('Hidden a')).toBeDisabled();
    await user.type(screen.getByLabelText('Vietnamese label c'), 'Trường C mới');
    await user.click(screen.getByLabelText('Down c'));
    await user.click(screen.getByRole('button', { name: 'Save draft' }));
    await waitFor(() =>
      expect(saved).toEqual({
        layout: { fields: [{ key: 'a' }, { key: 'c', labelVi: 'Trường C mới' }, { key: 'b', hidden: true }] },
        note: null,
      }),
    );
    const versions = screen.getByText('Versions').closest('.ant-card') as HTMLElement;
    await user.click(within(versions).getByRole('button', { name: 'Revert to this version' }));
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(reverted).toBe(true));
  });

  it('is read-only without the update permission', async () => {
    server.use(asMe(meSaas(P.FORM_LAYOUT_VIEW)));
    renderPage(<FormLayoutsPage />, { registry: { customizableForms: [def] } });
    expect((await screen.findAllByText('Test form')).length).toBeGreaterThan(0);
    await waitFor(() => expect(screen.getByLabelText('Hidden b')).toBeDisabled());
    expect(screen.queryByRole('button', { name: 'Save draft' })).not.toBeInTheDocument();
  });

  it('says when no module offers a form', async () => {
    renderPage(<FormLayoutsPage />);
    expect(await screen.findByText('No module offers customisable forms yet.')).toBeInTheDocument();
  });
});
