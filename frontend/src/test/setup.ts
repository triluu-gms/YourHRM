import '@testing-library/jest-dom/vitest';
import { afterAll, afterEach, beforeAll } from 'vitest';
import { cleanup, configure } from '@testing-library/react';
import { server } from './server';
import '@/shared/i18n';

// Ant Design pages are heavy in jsdom; the default 1 s for findBy*/waitFor flakes on a cold run, and 3 s still
// flakes when many module test files run in parallel workers. Keep well under `testTimeout` (15 s).
configure({ asyncUtilTimeout: 8000 });

// Ant Design needs matchMedia and ResizeObserver in jsdom.
Object.defineProperty(window, 'matchMedia', {
  writable: true,
  value: (query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  }),
});
class ResizeObserverStub {
  observe() {}
  unobserve() {}
  disconnect() {}
}
(globalThis as unknown as { ResizeObserver: typeof ResizeObserverStub }).ResizeObserver = ResizeObserverStub;
// Under jsdom, File/Blob are jsdom's while FormData and fetch are Node's (undici), which cannot serialise a jsdom
// Blob: the multipart body aborts ("Premature close") and an MSW handler's request.formData() fails. Re-wrap such
// entries as Node Files before the request leaves, so upload tests can read the multipart body.
// Installed after server.listen(), so it wraps MSW's interceptor rather than being bypassed by it.
// (imported by name so the app's tsconfig, which has no Node types, still checks this file)
const { File: NodeFile } = (await import(/* @vite-ignore */ 'node:buffer' as string)) as { File: typeof File };
const withNodeFiles = (fetchImpl: typeof fetch): typeof fetch => async (input, init) => {
  if (init?.body instanceof FormData) {
    const form = new FormData();
    for (const [name, value] of init.body.entries()) {
      if (typeof value === 'string') {
        form.append(name, value);
      } else {
        form.append(
          name,
          new NodeFile([await value.arrayBuffer()], value.name, { type: value.type, lastModified: value.lastModified }),
        );
      }
    }
    init = { ...init, body: form };
  }
  return fetchImpl(input, init);
};
// jsdom resolves the SPA's relative URLs against http://localhost:3000 — the origin of the MSW handlers.
let mswFetch: typeof fetch;
beforeAll(() => {
  server.listen({ onUnhandledFrame: 'error' });
  mswFetch = globalThis.fetch;
  globalThis.fetch = withNodeFiles(mswFetch);
});
afterEach(() => {
  server.resetHandlers();
  cleanup();
});
afterAll(() => {
  globalThis.fetch = mswFetch;
  server.close();
});
