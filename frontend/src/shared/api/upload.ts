import { ApiProblem, type ProblemDetail } from './http';

/**
 * The server's global multipart limit per file (`spring.servlet.multipart.max-file-size`, D-rec-r3-dev4-01: 20MB; Spring
 * reads `MB` as 1024 × 1024 bytes). The only place the frontend states it: if the Architect picks another figure, change
 * this line together with `application.yml`. Per-type limits below it (e.g. a rec CV) stay the server's 422
 * `file-too-large`.
 */
export const MAX_UPLOAD_BYTES = 20 * 1024 * 1024;

/** Problem code of the server's 413 (`ProblemDetailsExceptionHandler`), reused for the client-side check. */
export const UPLOAD_TOO_LARGE = 'upload-too-large';

/** Bytes → MB (1024 × 1024) with at most one decimal: 20971520 → 20, 1572864 → 1.5. */
export function bytesToMb(bytes: number): number {
  return Math.round((bytes / (1024 * 1024)) * 10) / 10;
}

/** True when the file is over the limit (default: the global per-file limit). A file of exactly the limit passes. */
export function isFileTooLarge(file: Pick<Blob, 'size'>, maxBytes: number = MAX_UPLOAD_BYTES): boolean {
  return file.size > maxBytes;
}

/**
 * The same problem the server answers with (413 `upload-too-large`, `maxUploadBytes`), built on the client so a file
 * refused before sending shows exactly the server's message through `useFeedback().failed` / `ProblemAlert`.
 */
export function uploadTooLargeProblem(maxBytes: number = MAX_UPLOAD_BYTES): ApiProblem {
  return new ApiProblem({
    status: 413,
    code: UPLOAD_TOO_LARGE,
    detail: "The upload exceeds the server's size limit per file or per request",
    maxUploadBytes: maxBytes,
  });
}

/**
 * Checks a file before it is sent: null when it may go, else the `upload-too-large` problem to show. For antd
 * `Upload`, `beforeUpload` returns `false` (or `Upload.LIST_IGNORE`) when this is not null.
 */
export function checkUploadSize(file: Pick<Blob, 'size'>, maxBytes: number = MAX_UPLOAD_BYTES): ApiProblem | null {
  return isFileTooLarge(file, maxBytes) ? uploadTooLargeProblem(maxBytes) : null;
}

/**
 * Interpolation values for the `error.<code>` message of a problem: `maxMb` for `upload-too-large` (from
 * `maxUploadBytes`, else the global limit, so the message never shows a raw placeholder). Other codes: none. Extensions
 * are not passed through wholesale, since names like `count` or `context` would change how i18next picks the key.
 */
export function problemMessageParams(problem: ProblemDetail): Record<string, number> {
  if (problem.code !== UPLOAD_TOO_LARGE) return {};
  const max = typeof problem.maxUploadBytes === 'number' && problem.maxUploadBytes > 0 ? problem.maxUploadBytes : MAX_UPLOAD_BYTES;
  return { maxMb: bytesToMb(max) };
}
