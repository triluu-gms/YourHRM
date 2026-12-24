import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from './server';

/** What an MSW handler sees of a multipart part. */
type Seen = string | { name: string; type: string; text: string };

/** POSTs `body` through the app's fetch (setup.ts wrapper + MSW) and returns the parts as the handler read them. */
async function postThroughMsw(body: FormData): Promise<Record<string, Seen>> {
  let seen: Record<string, Seen> | undefined;
  server.use(
    http.post(`${API}/test/multipart`, async ({ request }) => {
      const form = await request.formData();
      seen = {};
      for (const [name, value] of form.entries()) {
        seen[name] = typeof value === 'string' ? value : { name: value.name, type: value.type, text: await value.text() };
      }
      return HttpResponse.json({ ok: true }, { status: 201 });
    }),
  );
  const response = await fetch(`${API}/test/multipart`, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Idempotency-Key': 'k-1' },
    body,
  });
  expect(response.status).toBe(201);
  return seen!;
}

// D-rec-r4-dev2-05: a Blob part that is not a File used to reach MSW as the string "[object File]".
describe('multipart bodies through the test fetch wrapper', () => {
  it('a JSON Blob part, a File part and a text part reach the MSW handler intact', async () => {
    const body = new FormData();
    body.append('application', new Blob([JSON.stringify({ employmentId: 'e-1', note: 'Kế toán' })], { type: 'application/json' }));
    body.append('cv', new File(['%PDF-1.4 hồ sơ'], 'cv-nguyễn.pdf', { type: 'application/pdf' }));
    body.append('documentTypeCode', 'REC_CV');

    const seen = await postThroughMsw(body);

    expect(seen.application).toEqual({
      name: 'blob',
      type: 'application/json',
      text: '{"employmentId":"e-1","note":"Kế toán"}',
    });
    expect(seen.cv).toEqual({ name: 'cv-nguyễn.pdf', type: 'application/pdf', text: '%PDF-1.4 hồ sơ' });
    expect(seen.documentTypeCode).toBe('REC_CV');
  });

  it('keeps binary bytes and the caller headers', async () => {
    let bytes: number[] | undefined;
    let headers: Headers | undefined;
    server.use(
      http.post(`${API}/test/binary`, async ({ request }) => {
        headers = request.headers;
        const file = (await request.formData()).get('file') as File;
        bytes = Array.from(new Uint8Array(await file.arrayBuffer()));
        return HttpResponse.json({});
      }),
    );
    const body = new FormData();
    body.append('file', new File([new Uint8Array([0, 255, 13, 10, 128])], 'raw.bin', { type: 'application/octet-stream' }));
    await fetch(`${API}/test/binary`, { method: 'POST', headers: { 'Idempotency-Key': 'k-2' }, body });

    expect(bytes).toEqual([0, 255, 13, 10, 128]);
    expect(headers?.get('Idempotency-Key')).toBe('k-2');
    expect(headers?.get('Content-Type')).toMatch(/^multipart\/form-data; boundary=/);
  });
});
