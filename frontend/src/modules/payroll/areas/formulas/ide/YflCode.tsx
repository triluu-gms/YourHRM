import type { CSSProperties } from 'react';
import { tokenize, type YflTokenType } from './yflTokens';

/** Colours of the token types (readable on the light code background; not the only cue: monospace + order). */
const COLOURS: Partial<Record<YflTokenType, string>> = {
  number: '#0958d9',
  string: '#389e0d',
  boolean: '#c41d7f',
  function: '#531dab',
  identifier: '#874d00',
  operator: '#cf1322',
  unknown: '#ff4d4f',
};

/** A YFL text with syntax highlighting (BR-PAY-006), read-only. */
export function YflCode({ text, style }: { text: string; style?: CSSProperties }) {
  return (
    <pre
      data-testid="yfl-code"
      style={{ fontFamily: 'monospace', whiteSpace: 'pre-wrap', margin: 0, padding: 8, background: '#fafafa', borderRadius: 4, ...style }}
    >
      {tokenize(text).map((t, i) =>
        t.type === 'space' || t.type === 'punct' ? (
          <span key={i}>{t.text}</span>
        ) : (
          <span
            key={i}
            className={`yfl-${t.type}`}
            style={{ color: COLOURS[t.type], fontWeight: t.type === 'function' ? 600 : undefined, textDecoration: t.type === 'unknown' ? 'underline wavy' : undefined }}
          >
            {t.text}
          </span>
        ),
      )}
    </pre>
  );
}
