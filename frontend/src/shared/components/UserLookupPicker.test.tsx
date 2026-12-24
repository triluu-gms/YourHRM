import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { lookupUsers, userLookupLabel, UserLookupPicker, type UserLookupItem } from './UserLookupPicker';

const AN = '018f0000-0000-7000-8000-00000000a101';
const BINH = '018f0000-0000-7000-8000-00000000a102';
const ME = '018f0000-0000-7000-8000-00000000a103';

const people: UserLookupItem[] = [
  { userId: AN, displayName: 'Nguyễn Văn An', jobTitleName: 'Nhân viên KD', orgUnitName: 'Phòng Kinh doanh' },
  { userId: BINH, displayName: 'Nguyễn Văn Bình', jobTitleName: null, orgUnitName: null },
  { userId: ME, displayName: 'Nguyễn Văn Tôi', jobTitleName: null, orgUnitName: null },
];

function mockLookup(calls: URLSearchParams[]) {
  server.use(
    http.get(`${API}/core/users/lookup`, ({ request }) => {
      const params = new URL(request.url).searchParams;
      calls.push(params);
      return HttpResponse.json(params.get('q') === 'zzz' ? [] : people);
    }),
  );
}

async function pickOption(title: string, user: ReturnType<typeof userEvent.setup>) {
  const option = await waitFor(() => {
    const el = document.querySelector(
      `.ant-select-dropdown:not(.ant-select-dropdown-hidden) .ant-select-item-option[title="${title}"]`,
    );
    expect(el).not.toBeNull();
    return el as HTMLElement;
  });
  await user.click(option);
}

function Harness({ onValue, initial, initialLabel }: { onValue: (v?: string) => void; initial?: string; initialLabel?: string }) {
  const [value, setValue] = useState<string | undefined>(initial);
  return (
    <UserLookupPicker
      id="delegate"
      value={value}
      valueLabel={initialLabel}
      excludeUserIds={[ME]}
      onChange={(v) => {
        setValue(v);
        onValue(v);
      }}
    />
  );
}

describe('lookupUsers', () => {
  it('does not call the server under 2 characters and clamps the limit', async () => {
    const calls: URLSearchParams[] = [];
    mockLookup(calls);
    expect(await lookupUsers(' a ')).toEqual([]);
    expect(calls).toHaveLength(0);
    await lookupUsers(' nguyen ', 500);
    expect(calls[0]!.get('q')).toBe('nguyen');
    expect(calls[0]!.get('limit')).toBe('50');
    await lookupUsers('nguyen');
    expect(calls[1]!.get('limit')).toBe('20');
  });

  it('labels a user with the known parts only', () => {
    expect(userLookupLabel(people[0]!)).toBe('Nguyễn Văn An · Nhân viên KD · Phòng Kinh doanh');
    expect(userLookupLabel(people[1]!)).toBe('Nguyễn Văn Bình');
  });
});

describe('UserLookupPicker', () => {
  it('searches by name, hides excluded users and returns the user id', async () => {
    const calls: URLSearchParams[] = [];
    mockLookup(calls);
    await changeLanguage('vi');
    const user = userEvent.setup();
    let picked: string | undefined;
    renderPage(<Harness onValue={(v) => (picked = v)} />);
    const box = await screen.findByRole('combobox');
    await user.click(box);
    await user.type(box, 'nguyen');
    await pickOption('Nguyễn Văn An · Nhân viên KD · Phòng Kinh doanh', user);
    expect(picked).toBe(AN);
    expect(calls.at(-1)!.get('q')).toBe('nguyen');
    expect(document.querySelector('.ant-select-item-option[title="Nguyễn Văn Tôi"]')).toBeNull();
    // the chosen user stays labelled by name, never by id
    await waitFor(() =>
      expect(document.querySelector('.ant-select-selection-item')?.textContent).toBe('Nguyễn Văn An'),
    );
    expect(document.querySelector('.ant-select-selector')?.textContent).not.toMatch(/018f0000/);
  }, 20_000);

  it('says so when nothing matches and shows a preset value by its label', async () => {
    mockLookup([]);
    await changeLanguage('vi');
    const user = userEvent.setup();
    renderPage(<Harness onValue={() => undefined} initial={BINH} initialLabel="Nguyễn Văn Bình" />);
    expect(await screen.findByText('Nguyễn Văn Bình')).toBeInTheDocument();
    const box = await screen.findByRole('combobox');
    await user.click(box);
    await user.type(box, 'zzz');
    expect(await screen.findByText('Không tìm thấy người dùng')).toBeInTheDocument();
  }, 20_000);
});
