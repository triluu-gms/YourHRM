/**
 * Tokenizer of YFL 1.0 for syntax highlighting (BR-PAY-006), following the lexer of `Yfl.g4` (case-insensitive):
 * numbers with '.', double-quoted strings ("" escapes a quote), TRUE / FALSE, identifiers (a function when followed by
 * '('), operators, parentheses, commas and whitespace. Anything else is `unknown`, so the joined token texts always
 * equal the input. Pure; the server stays the only judge of validity.
 */
export type YflTokenType = 'number' | 'string' | 'boolean' | 'function' | 'identifier' | 'operator' | 'punct' | 'space' | 'unknown';

export interface YflToken {
  type: YflTokenType;
  text: string;
}

const OPERATORS = ['<=', '>=', '<>', '+', '-', '*', '/', '&', '=', '<', '>'];

export function tokenize(src: string): YflToken[] {
  const out: YflToken[] = [];
  let i = 0;
  while (i < src.length) {
    const rest = src.slice(i);
    let m: RegExpMatchArray | null;
    if ((m = rest.match(/^[ \t\r\n]+/))) {
      out.push({ type: 'space', text: m[0] });
    } else if ((m = rest.match(/^[0-9]+(\.[0-9]+)?/))) {
      out.push({ type: 'number', text: m[0] });
    } else if ((m = rest.match(/^"(?:[^"\r\n]|"")*"?/))) {
      out.push({ type: 'string', text: m[0] });
    } else if ((m = rest.match(/^[A-Za-z_][A-Za-z0-9_]*/))) {
      const word = m[0] ?? '';
      const upper = word.toUpperCase();
      const next = src.slice(i + word.length).match(/^[ \t]*\(/);
      out.push({ type: upper === 'TRUE' || upper === 'FALSE' ? 'boolean' : next ? 'function' : 'identifier', text: word });
    } else {
      const ch = rest.charAt(0);
      const op = OPERATORS.find((o) => rest.startsWith(o));
      if (op) {
        out.push({ type: 'operator', text: op });
      } else if ('(),;'.includes(ch)) {
        out.push({ type: 'punct', text: ch });
      } else {
        out.push({ type: 'unknown', text: ch });
      }
    }
    i += out[out.length - 1]?.text.length ?? 1;
  }
  return out;
}
