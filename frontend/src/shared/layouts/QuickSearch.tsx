import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { Button, Empty, Input, Modal, Tag, Typography, type InputRef } from 'antd';
import { EnterOutlined, SearchOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { flattenMenu, matchesQuery, WORKSPACES, type MenuEntry } from '@/shared/navigation';

const MAX_RESULTS = 50;
const IS_MAC = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);
const QUICK_SEARCH_SHORTCUT = IS_MAC ? '⌘K' : 'Ctrl K';

/**
 * Header command palette (Ctrl/⌘+K): jump to any page of the menu the user may open. Matches the label, its groups
 * and its workspace, with or without Vietnamese accents.
 */
export function QuickSearch({ entries, compact }: { entries: MenuEntry[]; compact?: boolean }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const inputRef = useRef<InputRef>(null);
  const listRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setOpen((o) => !o);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const leaves = useMemo(() => {
    const workspaceLabel = Object.fromEntries(WORKSPACES.map((w) => [w.key, t(w.labelKey)]));
    return flattenMenu(entries).map((leaf) => {
      const label = t(leaf.labelKey);
      const trail = leaf.trail.map((k) => t(k));
      const workspace = workspaceLabel[leaf.workspace] ?? '';
      return {
        ...leaf,
        label,
        trail,
        workspaceText: workspace,
        haystack: [label, ...trail, workspace].join(' '),
      };
    });
  }, [entries, t]);

  const results = useMemo(
    () => leaves.filter((l) => matchesQuery(l.haystack, query)).slice(0, MAX_RESULTS),
    [leaves, query],
  );

  const close = () => {
    setOpen(false);
    setQuery('');
    setActive(0);
  };
  const go = (path: string) => {
    close();
    void navigate({ to: path });
  };

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      if (results.length === 0) return;
      const next = (active + (e.key === 'ArrowDown' ? 1 : -1) + results.length) % results.length;
      setActive(next);
      listRef.current?.querySelector(`[data-index="${next}"]`)?.scrollIntoView?.({ block: 'nearest' });
    } else if (e.key === 'Enter') {
      const hit = results[active];
      if (hit) go(hit.path);
    }
  };

  return (
    <>
      <Button
        icon={<SearchOutlined />}
        onClick={() => setOpen(true)}
        aria-label={t('nav.quickSearch.open')}
        style={{ color: 'rgba(0,0,0,0.45)' }}
      >
        {compact ? null : (
          <>
            {t('nav.quickSearch.button')}
            <Typography.Text keyboard style={{ marginLeft: 8, fontSize: 11 }}>
              {QUICK_SEARCH_SHORTCUT}
            </Typography.Text>
          </>
        )}
      </Button>
      <Modal
        open={open}
        onCancel={close}
        footer={null}
        closable={false}
        width={600}
        style={{ top: 80 }}
        styles={{ body: { padding: 0 } }}
        afterOpenChange={(visible) => visible && inputRef.current?.focus()}
        destroyOnHidden
      >
        <Input
          ref={inputRef}
          size="large"
          variant="borderless"
          prefix={<SearchOutlined />}
          placeholder={t('nav.quickSearch.placeholder')}
          value={query}
          onChange={(e) => {
            setQuery(e.target.value);
            setActive(0);
          }}
          onKeyDown={onKeyDown}
          aria-label={t('nav.quickSearch.placeholder')}
          style={{ padding: '12px 16px', borderBottom: '1px solid #f0f0f0' }}
        />
        <div ref={listRef} role="listbox" style={{ maxHeight: 420, overflowY: 'auto', padding: 8 }}>
          {results.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('nav.quickSearch.empty')} />
          ) : (
            results.map((r, i) => (
              <div
                key={r.path}
                data-index={i}
                role="option"
                aria-selected={i === active}
                onMouseEnter={() => setActive(i)}
                onClick={() => go(r.path)}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 12,
                  padding: '8px 12px',
                  borderRadius: 6,
                  cursor: 'pointer',
                  background: i === active ? 'rgba(22,119,255,0.08)' : undefined,
                }}
              >
                <div style={{ flex: 1, minWidth: 0 }}>
                  <div>{r.label}</div>
                  {r.trail.length > 0 ? (
                    <Typography.Text type="secondary" ellipsis style={{ fontSize: 12 }}>
                      {r.trail.join(' › ')}
                    </Typography.Text>
                  ) : null}
                </div>
                <Tag bordered={false}>{r.workspaceText}</Tag>
                <EnterOutlined
                  style={{ visibility: i === active ? 'visible' : 'hidden', color: 'rgba(0,0,0,0.45)' }}
                />
              </div>
            ))
          )}
        </div>
        <div
          style={{
            padding: '6px 16px',
            borderTop: '1px solid #f0f0f0',
            fontSize: 12,
            color: 'rgba(0,0,0,0.45)',
          }}
        >
          {t('nav.quickSearch.hint')}
        </div>
      </Modal>
    </>
  );
}
