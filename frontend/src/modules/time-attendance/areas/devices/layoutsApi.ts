import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Tenant-defined punch file layouts (P2C US-ATT-017, BR-ATT-021; backend `web.punch.PunchLayoutController`): which
 * header of a vendor / legacy export holds which punch field, and its date / time / direction formats. A file is
 * previewed and converted into the standard template, which then goes through Core's import `ATT_PUNCH_EXCEL`.
 */

/** Field keys of `PunchLayouts.FIELDS`. */
export const LAYOUT_FIELDS = ['terminal', 'enrol_id', 'employee_no', 'punch_date', 'punch_time', 'date_time', 'direction', 'verify_method'] as const;
export type LayoutField = (typeof LAYOUT_FIELDS)[number];

/** Core import type the converted workbook is uploaded to. */
export const STANDARD_IMPORT_TYPE = 'ATT_PUNCH_EXCEL';

/** `PunchLayoutService.LayoutView`. */
export interface PunchLayoutView {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  headerRow: number;
  columns: Partial<Record<LayoutField, string>>;
  datePattern?: string | null;
  timePattern?: string | null;
  dateTimePattern?: string | null;
  directionIn: string[];
  directionOut: string[];
  defaultTerminal?: string | null;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
  updatedAt?: ISOInstant | null;
  updatedBy?: UUID | null;
}

export interface PunchLayoutRequest {
  code?: string;
  nameVi: string;
  nameEn?: string | null;
  headerRow: number;
  columns: Partial<Record<LayoutField, string>>;
  datePattern?: string | null;
  timePattern?: string | null;
  dateTimePattern?: string | null;
  directionIn: string[];
  directionOut: string[];
  defaultTerminal?: string | null;
  status?: string;
  version?: number;
}

/** `PunchLayouts.StandardRow`. */
export interface StandardRow {
  sourceRow: number;
  terminal?: string | null;
  enrolId?: string | null;
  employeeNo?: string | null;
  date: ISODate;
  time: string;
  direction?: string | null;
  verifyMethod?: string | null;
}

/** `PunchLayouts.RowError`. */
export interface LayoutRowError {
  row: number;
  field: string;
  code: string;
}

/** `PunchLayoutService.Preview`. */
export interface LayoutPreview {
  layoutId: UUID;
  convertedRows: number;
  sample: StandardRow[];
  errors: LayoutRowError[];
  unmappedHeaders: string[];
  targetImportType: string;
}

const BASE = '/attendance/punch-layouts';

const fileForm = (file: File) => {
  const form = new FormData();
  form.append('file', file);
  return form;
};

export const punchLayoutsApi = {
  list: () => http.get<PunchLayoutView[]>(BASE),
  create: (body: PunchLayoutRequest) => http.post<PunchLayoutView>(BASE, body),
  update: (id: UUID, body: PunchLayoutRequest) => http.put<PunchLayoutView>(`${BASE}/${id}`, body),
  preview: (id: UUID, file: File) => http.post<LayoutPreview>(`${BASE}/${id}/preview`, fileForm(file)),
  /** The standard workbook (binary). */
  convert: (id: UUID, file: File) => http.post<Blob>(`${BASE}/${id}/convert`, fileForm(file)),
};

const layoutKeys = { all: ['att', 'punch-layouts'] as const };

export const usePunchLayouts = () => useQuery({ queryKey: layoutKeys.all, queryFn: punchLayoutsApi.list });

export function useSavePunchLayout() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: PunchLayoutRequest }) => (id ? punchLayoutsApi.update(id, body) : punchLayoutsApi.create(body)),
    onSuccess: () => void qc.invalidateQueries({ queryKey: layoutKeys.all }),
  });
}

export const usePreviewPunchFile = () =>
  useMutation({ mutationFn: ({ id, file }: { id: UUID; file: File }) => punchLayoutsApi.preview(id, file) });

export const useConvertPunchFile = () =>
  useMutation({ mutationFn: ({ id, file }: { id: UUID; file: File }) => punchLayoutsApi.convert(id, file) });

/** "IN, 0, Check-in" → ["IN", "0", "Check-in"]. */
export function parseValues(text: string | undefined | null): string[] {
  return (text ?? '')
    .split(/[,;\n]/)
    .map((v) => v.trim())
    .filter(Boolean);
}
