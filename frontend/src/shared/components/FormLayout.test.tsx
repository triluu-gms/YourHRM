import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen } from '@/test/render';
import { LayoutField, LayoutFields, resolveItems, type FormDefinition } from './FormLayout';

const def: FormDefinition = {
  key: 'test.form',
  ns: 'x',
  titleKey: 'x',
  fields: [{ key: 'a', labelKey: 'a', locked: true }, { key: 'b', labelKey: 'b' }, { key: 'c', labelKey: 'c' }],
};

describe('resolveItems', () => {
  it('orders listed items first, keeps locked items visible, picks the label of the language', () => {
    const r = resolveItems(def.fields, [{ key: 'c', labelEn: 'See' }, { key: 'a', hidden: true }, { key: 'b', hidden: true }], 'en');
    expect(r.get('c')).toEqual({ key: 'c', order: 0, hidden: false, label: 'See' });
    expect(r.get('a')!.hidden).toBe(false);
    expect(r.get('b')!.hidden).toBe(true);
    expect(resolveItems(def.fields, undefined, 'vi').get('b')!.order).toBe(1001);
  });
});

describe('LayoutFields', () => {
  it('applies the published layout: hidden field gone, relabelled, reordered', async () => {
    server.use(
      http.get(`${API}/saas/form-layouts/test.form/effective`, () =>
        HttpResponse.json({ formKey: 'test.form', version: 3, layout: { fields: [{ key: 'c', labelVi: 'Ô C' }, { key: 'b', hidden: true }] } }),
      ),
    );
    renderPage(
      <LayoutFields form={def}>
        {['a', 'b', 'c'].map((k) => (
          <LayoutField key={k} name={k} label={`Label ${k}`}>
            {(label) => <label data-testid={`f-${k}`}>{label}</label>}
          </LayoutField>
        ))}
      </LayoutFields>,
    );
    expect(await screen.findByText('Ô C')).toBeInTheDocument();
    expect(screen.queryByTestId('f-b')).not.toBeInTheDocument();
    expect(screen.getByTestId('f-c').parentElement).toHaveStyle({ order: '0' });
    expect(screen.getByText('Label a')).toBeInTheDocument();
  });

  it('shows the default form when the layout cannot be read', async () => {
    server.use(http.get(`${API}/saas/form-layouts/test.form/effective`, () => HttpResponse.json({}, { status: 500 })));
    renderPage(
      <LayoutFields form={def}>
        <LayoutField name="b" label="Label b">
          {(label) => <span>{label}</span>}
        </LayoutField>
      </LayoutFields>,
    );
    expect(await screen.findByText('Label b')).toBeInTheDocument();
  });
});
