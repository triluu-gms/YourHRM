import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  formulasApi,
  legalValuesApi,
  lookupTablesApi,
  type FormulaBody,
  type FormulaVersionBody,
  type LookupVersionBody,
  type TableBody,
} from './api';

/** Formulas hang under `['pay', 'formulas']` (the shared formula picker too), lookup tables under `['pay', 'lookup-tables']`. */
export const formulaKeys = {
  all: ['pay', 'formulas'] as const,
  list: (status?: string) => ['pay', 'formulas', 'list', status ?? ''] as const,
  one: (id: UUID) => ['pay', 'formulas', 'one', id] as const,
  catalogue: (asOf: ISODate) => ['pay', 'formulas', 'catalogue', asOf] as const,
};

export const tableKeys = {
  all: ['pay', 'lookup-tables'] as const,
  list: (status?: string) => ['pay', 'lookup-tables', 'list', status ?? ''] as const,
  one: (id: UUID) => ['pay', 'lookup-tables', 'one', id] as const,
};

export const useFormulas = (status?: string) =>
  useQuery({ queryKey: formulaKeys.list(status), queryFn: () => formulasApi.list(status) });
export const useFormula = (id: UUID) => useQuery({ queryKey: formulaKeys.one(id), queryFn: () => formulasApi.get(id) });
export const useFormulaCatalogue = (asOf: ISODate) =>
  useQuery({ queryKey: formulaKeys.catalogue(asOf), queryFn: () => formulasApi.catalogue(asOf), staleTime: 5 * 60_000 });

function useInvalidating<A, R>(key: readonly unknown[], fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: key }) });
}

export const useCreateFormula = () => useInvalidating(formulaKeys.all, (b: FormulaBody) => formulasApi.create(b));
export const useUpdateFormula = (id: UUID) => useInvalidating(formulaKeys.all, (b: FormulaBody) => formulasApi.update(id, b));
export const useSaveFormulaVersion = (id: UUID) =>
  useInvalidating(formulaKeys.all, ({ versionId, body }: { versionId?: UUID; body: FormulaVersionBody }) =>
    versionId ? formulasApi.updateVersion(id, versionId, body) : formulasApi.createVersion(id, body),
  );
export const useDeleteFormulaVersion = (id: UUID) =>
  useInvalidating(formulaKeys.all, ({ versionId, version }: { versionId: UUID; version: number }) =>
    formulasApi.deleteVersion(id, versionId, version),
  );
export const usePublishFormulaVersion = (id: UUID) =>
  useInvalidating(formulaKeys.all, ({ versionId, version, closeOpenEnded }: { versionId: UUID; version: number; closeOpenEnded: boolean }) =>
    formulasApi.publish(id, versionId, version, closeOpenEnded),
  );
export const useRetireFormulaVersion = (id: UUID) =>
  useInvalidating(formulaKeys.all, ({ versionId, version }: { versionId: UUID; version: number }) =>
    formulasApi.retire(id, versionId, version),
  );
export const useValidateFormula = () =>
  useMutation({ mutationFn: (b: { expression: string; resultType?: string | null; asOf: ISODate }) => formulasApi.validate(b) });

export const useLookupTables = (status?: string) =>
  useQuery({ queryKey: tableKeys.list(status), queryFn: () => lookupTablesApi.list(status) });
export const useLookupTable = (id: UUID) => useQuery({ queryKey: tableKeys.one(id), queryFn: () => lookupTablesApi.get(id) });
export const useCreateTable = () => useInvalidating(tableKeys.all, (b: TableBody) => lookupTablesApi.create(b));
export const useUpdateTable = (id: UUID) => useInvalidating(tableKeys.all, (b: TableBody) => lookupTablesApi.update(id, b));
export const useSaveTableVersion = (id: UUID) =>
  useInvalidating(tableKeys.all, ({ versionId, body }: { versionId?: UUID; body: LookupVersionBody }) =>
    versionId ? lookupTablesApi.updateVersion(id, versionId, body) : lookupTablesApi.createVersion(id, body),
  );
export const useDeleteTableVersion = (id: UUID) =>
  useInvalidating(tableKeys.all, ({ versionId, version }: { versionId: UUID; version: number }) =>
    lookupTablesApi.deleteVersion(id, versionId, version),
  );
export const usePublishTableVersion = (id: UUID) =>
  useInvalidating(tableKeys.all, ({ versionId, version, closeOpenEnded }: { versionId: UUID; version: number; closeOpenEnded: boolean }) =>
    lookupTablesApi.publish(id, versionId, version, closeOpenEnded),
  );
export const useRetireTableVersion = (id: UUID) =>
  useInvalidating(tableKeys.all, ({ versionId, version }: { versionId: UUID; version: number }) =>
    lookupTablesApi.retire(id, versionId, version),
  );

export const useLegalValues = (params: { legalEntityId: UUID; from: ISODate; to: ISODate; key?: string[] } | null) =>
  useQuery({
    queryKey: ['pay', 'legal-values', params] as const,
    queryFn: () => legalValuesApi.preview(params!),
    enabled: !!params,
    retry: false,
  });
