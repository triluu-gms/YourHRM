import { describe, expect, it } from 'vitest';
import { fireEvent, renderPage, screen, userEvent, waitFor } from '@/test/render';
import type { MenuEntry } from '@/shared/navigation';
import { QuickSearch } from './QuickSearch';

const entries: MenuEntry[] = [
  {
    key: 'access',
    labelKey: 'nav.access',
    children: [
      { key: 'users', labelKey: 'nav.users', path: '/core/users' },
      { key: 'roles', labelKey: 'nav.roles', path: '/core/roles' },
    ],
  },
  {
    key: 'employer',
    labelKey: 'nav.employer',
    workspace: 'organization',
    children: [{ key: 'legal-entities', labelKey: 'nav.legalEntities', path: '/core/legal-entities' }],
  },
];

describe('QuickSearch', () => {
  it('opens with Ctrl+K, matches without accents and opens the highlighted page with Enter', async () => {
    const { router } = renderPage(<QuickSearch entries={entries} />);
    await screen.findByRole('button', { name: /tìm nhanh chức năng/i });

    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    const input = await screen.findByRole('textbox', { name: /gõ tên chức năng/i });
    expect(screen.getAllByRole('option')).toHaveLength(3);

    await userEvent.type(input, 'phap nhan');
    const options = screen.getAllByRole('option');
    expect(options).toHaveLength(1);
    expect(options[0]).toHaveTextContent('Pháp nhân');
    expect(options[0]).toHaveTextContent('Tổ chức');

    await userEvent.keyboard('{Enter}');
    await waitFor(() => expect(router.state.location.pathname).toBe('/core/legal-entities'));
  });

  it('moves the highlight with the arrow keys and shows an empty state', async () => {
    const { router } = renderPage(<QuickSearch entries={entries} />);
    await userEvent.click(await screen.findByRole('button', { name: /tìm nhanh chức năng/i }));
    const input = await screen.findByRole('textbox', { name: /gõ tên chức năng/i });

    await userEvent.type(input, '{ArrowDown}');
    expect(screen.getAllByRole('option')[1]).toHaveAttribute('aria-selected', 'true');
    await userEvent.keyboard('{Enter}');
    await waitFor(() => expect(router.state.location.pathname).toBe('/core/roles'));

    await userEvent.click(screen.getByRole('button', { name: /tìm nhanh chức năng/i }));
    await userEvent.type(await screen.findByRole('textbox', { name: /gõ tên chức năng/i }), 'xyz');
    expect(screen.getByText('Không tìm thấy chức năng phù hợp')).toBeInTheDocument();
  });
});
