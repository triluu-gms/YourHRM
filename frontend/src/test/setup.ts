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

// Multipart bodies under jsdom (D-rec-r4-dev2-05). File, Blob and FormData are jsdom's while fetch, Request and
// Response are Node's (undici), and the two do not mix:
// - jsdom's FormData stores any non-jsdom Blob as the string "[object File]", and Node's fetch cannot serialise
//   jsdom's FormData or its Blob parts;
// - a Node FormData of Node Files, sent as a stream, aborts in MSW ("Premature close", content-length mismatch);
// - undici's multipart parser (request.formData() in an MSW handler) builds its file parts with the global File,
//   i.e. jsdom's, then asserts that they are Node Files.
// So, before a request leaves, `withMultipartBytes` copies every part into a Node FormData (Blob and File parts keep
// their bytes, type and file name; jsdom names a bare Blob part "blob", as a browser does) and sends it as a byte
// body with its multipart content type. `nodeFormData` parses a multipart body with Node's File as the global File
// for the duration of the parse, so a handler's request.formData() gives text parts as strings and Blob/File parts
// as Node Files (text(), arrayBuffer(), name, type; they are not `instanceof` jsdom's File).
// Node built-ins are imported by name so the app's tsconfig, which has no Node types, still checks this file.
const { File: NodeFile } = (await import(/* @vite-ignore */ 'node:buffer' as string)) as { File: typeof File };
const NodeFormData = (
  await new Response('', { headers: { 'Content-Type': 'application/x-www-form-urlencoded' } }).formData()
).constructor as typeof FormData;

/** The bytes of a Blob, jsdom's included (read with FileReader where a jsdom build lacks arrayBuffer()). */
function blobBytes(blob: Blob): Promise<ArrayBuffer> {
  if (typeof blob.arrayBuffer === 'function') return blob.arrayBuffer();
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result as ArrayBuffer);
    reader.onerror = () => reject(reader.error);
    reader.readAsArrayBuffer(blob);
  });
}

const isFormData = (body: unknown): body is FormData => Object.prototype.toString.call(body) === '[object FormData]';

const withMultipartBytes = (fetchImpl: typeof fetch): typeof fetch => async (input, init) => {
  if (init && isFormData(init.body)) {
    const form = new NodeFormData();
    for (const [name, value] of init.body.entries()) {
      if (typeof value === 'string') {
        form.append(name, value);
      } else {
        const file = value as Blob & Partial<Pick<File, 'name' | 'lastModified'>>;
        form.append(
          name,
          new NodeFile([await blobBytes(file)], file.name ?? 'blob', { type: file.type, lastModified: file.lastModified }),
        );
      }
    }
    const encoded = new Response(form);
    const headers = new Headers(init.headers ?? (input instanceof Request ? input.headers : undefined));
    headers.set('Content-Type', encoded.headers.get('Content-Type')!);
    init = { ...init, headers, body: new Uint8Array(await encoded.arrayBuffer()) };
  }
  return fetchImpl(input, init);
};

type FormDataReader = (this: Request | Response) => Promise<FormData>;
const responseFormData = Response.prototype.formData as FormDataReader;
const nodeFormData = (parse: FormDataReader): FormDataReader =>
  async function (this: Request | Response) {
    const contentType = this.headers.get('Content-Type') ?? '';
    if (!contentType.toLowerCase().startsWith('multipart/')) return parse.call(this);
    // buffer first, so the global File is swapped only for the (microtask-only) parse of an in-memory body
    const buffered = new Response(await this.arrayBuffer(), { headers: { 'Content-Type': contentType } });
    const scope = globalThis as unknown as { File: typeof File };
    const jsdomFile = scope.File;
    scope.File = NodeFile;
    try {
      return await responseFormData.call(buffered);
    } finally {
      scope.File = jsdomFile;
    }
  };
const formDataReaders = [Request.prototype, Response.prototype].map((proto) => [proto, proto.formData] as const);

// jsdom resolves the SPA's relative URLs against http://localhost:3000 — the origin of the MSW handlers.
let mswFetch: typeof fetch;
beforeAll(() => {
  server.listen({ onUnhandledFrame: 'error' });
  // installed after server.listen(), so it wraps MSW's interceptor rather than being bypassed by it
  mswFetch = globalThis.fetch;
  globalThis.fetch = withMultipartBytes(mswFetch);
  for (const [proto, parse] of formDataReaders) proto.formData = nodeFormData(parse);
});
afterEach(() => {
  server.resetHandlers();
  cleanup();
});
afterAll(() => {
  globalThis.fetch = mswFetch;
  for (const [proto, parse] of formDataReaders) proto.formData = parse;
  server.close();
});
