import { describe, expect, it } from 'vitest';
import { ApiProblem } from './http';
import {
  bytesToMb,
  checkUploadSize,
  isFileTooLarge,
  MAX_UPLOAD_BYTES,
  problemMessageParams,
  uploadTooLargeProblem,
} from './upload';

const file = (size: number) => ({ size });

describe('upload size check (D-rec-r3-dev4-03)', () => {
  it('matches the server limit of 20MB per file (D-rec-r3-dev4-01)', () => {
    expect(MAX_UPLOAD_BYTES).toBe(20 * 1024 * 1024);
    expect(bytesToMb(MAX_UPLOAD_BYTES)).toBe(20);
    expect(bytesToMb(1572864)).toBe(1.5);
  });

  it('lets a file under or at the limit through', () => {
    expect(isFileTooLarge(file(0))).toBe(false);
    expect(isFileTooLarge(file(MAX_UPLOAD_BYTES - 1))).toBe(false);
    expect(isFileTooLarge(file(MAX_UPLOAD_BYTES))).toBe(false);
    expect(checkUploadSize(file(1024))).toBeNull();
  });

  it('refuses a file over the limit with the server problem upload-too-large', () => {
    expect(isFileTooLarge(file(MAX_UPLOAD_BYTES + 1))).toBe(true);
    const problem = checkUploadSize(file(MAX_UPLOAD_BYTES + 1));
    expect(problem).toBeInstanceOf(ApiProblem);
    expect(problem?.status).toBe(413);
    expect(problem?.code).toBe('upload-too-large');
    expect(problem?.problem.maxUploadBytes).toBe(MAX_UPLOAD_BYTES);
  });

  it('takes a smaller limit when given one', () => {
    expect(isFileTooLarge(file(2048), 1024)).toBe(true);
    expect(checkUploadSize(file(2048), 1024)?.problem.maxUploadBytes).toBe(1024);
  });

  it('gives maxMb from the server maxUploadBytes, the global limit when absent, nothing for other codes', () => {
    expect(problemMessageParams(uploadTooLargeProblem(40 * 1024 * 1024).problem)).toEqual({ maxMb: 40 });
    expect(problemMessageParams({ status: 413, code: 'upload-too-large' })).toEqual({ maxMb: 20 });
    expect(problemMessageParams({ status: 422, code: 'file-too-large', maxUploadBytes: 5 })).toEqual({});
  });
});
