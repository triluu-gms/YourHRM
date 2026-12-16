import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { billingApi, type CorrectionInput, type StatementInput, type CampaignInput, type PromoInput, type SeriesInput, type TransferRequest } from './api';

/** Operator billing data hangs under `['platform', 'billing']`. */
export const billingKeys = {
  all: ['platform', 'billing'] as const,
  plans: () => ['platform', 'billing', 'plans'] as const,
  books: () => ['platform', 'billing', 'books'] as const,
  promos: () => ['platform', 'billing', 'promos'] as const,
  invoices: (f?: object) => (f ? (['platform', 'billing', 'invoices', f] as const) : (['platform', 'billing', 'invoices'] as const)),
  invoice: (tenantId: UUID, id: UUID) => ['platform', 'billing', 'invoice', tenantId, id] as const,
  series: () => ['platform', 'billing', 'series'] as const,
  payments: (f?: object) => (f ? (['platform', 'billing', 'payments', f] as const) : (['platform', 'billing', 'payments'] as const)),
  lines: (status?: string) => ['platform', 'billing', 'lines', status ?? ''] as const,
  credits: (tenantId: UUID) => ['platform', 'billing', 'credits', tenantId] as const,
  dunning: (tenantId: UUID) => ['platform', 'billing', 'dunning', tenantId] as const,
  campaigns: () => ['platform', 'billing', 'campaigns'] as const,
  signups: (status?: string) => ['platform', 'billing', 'signups', status ?? ''] as const,
  transfers: (tenantId?: UUID) => ['platform', 'billing', 'transfers', tenantId ?? ''] as const,
};

/** Every mutation of this slice may move invoices, balances and lists: refresh the whole slice. */
function useRefresh() {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: billingKeys.all });
}

function useAction<A, R>(fn: (a: A) => Promise<R>) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: fn, onSuccess: () => void refresh() });
}

export const usePlans = () => useQuery({ queryKey: billingKeys.plans(), queryFn: billingApi.plans });
export const usePriceBooks = () => useQuery({ queryKey: billingKeys.books(), queryFn: billingApi.priceBooks });
export const usePromoCodes = () => useQuery({ queryKey: billingKeys.promos(), queryFn: billingApi.promoCodes });
export const usePublishVersion = () => useAction((id: UUID) => billingApi.publishVersion(id));
export const usePublishBook = () => useAction((id: UUID) => billingApi.publishBook(id));
export const useCreatePromo = () => useAction((body: PromoInput) => billingApi.createPromo(body));
export const useSetPromoActive = () => useAction(({ code, active }: { code: string; active: boolean }) => billingApi.setPromoActive(code, active));

export const useInvoices = (f: { tenantId?: UUID; status?: string; limit?: number }) =>
  useQuery({ queryKey: billingKeys.invoices(f), queryFn: () => billingApi.invoices(f) });
export const useInvoice = (tenantId: UUID | undefined, id: UUID | undefined) =>
  useQuery({
    queryKey: billingKeys.invoice(tenantId ?? '', id ?? ''),
    queryFn: () => billingApi.invoice(tenantId as UUID, id as UUID),
    enabled: !!tenantId && !!id,
  });
export const useIssueInvoice = () => useAction(({ tenantId, id }: { tenantId: UUID; id: UUID }) => billingApi.issue(tenantId, id));
export const useDeleteDraft = () => useAction(({ tenantId, id }: { tenantId: UUID; id: UUID }) => billingApi.deleteDraft(tenantId, id));
export const useDispatch = () => useAction((_: void) => billingApi.dispatch());
export const useSeries = () => useQuery({ queryKey: billingKeys.series(), queryFn: billingApi.series });
export const useSaveSeries = () => useAction((body: SeriesInput) => billingApi.saveSeries(body));
export const useDunning = (tenantId: UUID | undefined) =>
  useQuery({ queryKey: billingKeys.dunning(tenantId ?? ''), queryFn: () => billingApi.dunning(tenantId as UUID), enabled: !!tenantId });

export const usePayments = (f: { tenantId?: UUID; status?: string }) =>
  useQuery({ queryKey: billingKeys.payments(f), queryFn: () => billingApi.payments(f) });
export const useStatementLines = (status?: string) =>
  useQuery({ queryKey: billingKeys.lines(status), queryFn: () => billingApi.statementLines(status) });
export const useMatchLine = () =>
  useAction(({ lineId, tenantId, invoiceId, note }: { lineId: UUID; tenantId: UUID; invoiceId: UUID; note?: string }) =>
    billingApi.match(lineId, { tenantId, invoiceId, note }),
  );
export const useIgnoreLine = () => useAction(({ lineId, note }: { lineId: UUID; note: string }) => billingApi.ignore(lineId, note));
export const useCredits = (tenantId: UUID | undefined) =>
  useQuery({ queryKey: billingKeys.credits(tenantId ?? ''), queryFn: () => billingApi.credits(tenantId as UUID), enabled: !!tenantId });
export const useRefund = () =>
  useAction(({ tenantId, amount, reason }: { tenantId: UUID; amount: number; reason: string }) => billingApi.refund(tenantId, amount, reason));

export const useCampaigns = () => useQuery({ queryKey: billingKeys.campaigns(), queryFn: billingApi.campaigns });
export const useSaveCampaign = () => useAction((body: CampaignInput) => billingApi.saveCampaign(body));
export const useSignups = (status?: string) => useQuery({ queryKey: billingKeys.signups(status), queryFn: () => billingApi.signups(status) });
export const useApproveSignup = () => useAction((id: UUID) => billingApi.approveSignup(id));
export const useRejectSignup = () => useAction(({ id, reason }: { id: UUID; reason: string }) => billingApi.rejectSignup(id, reason));

export const useTransfers = (tenantId?: UUID) =>
  useQuery({ queryKey: billingKeys.transfers(tenantId), queryFn: () => billingApi.transfers(tenantId) });
export const useRequestTransfer = () =>
  useAction(({ tenantId, body }: { tenantId: UUID; body: TransferRequest }) => billingApi.requestTransfer(tenantId, body));
export const useApproveTransfer = () => useAction(({ tenantId, id }: { tenantId: UUID; id: UUID }) => billingApi.approveTransfer(tenantId, id));
export const useRejectTransfer = () =>
  useAction(({ tenantId, id, note }: { tenantId: UUID; id: UUID; note: string }) => billingApi.rejectTransfer(tenantId, id, note));

export const useInvoiceRun = () => useAction((_: void) => billingApi.invoiceRun());
export const useDunningRun = () => useAction((_: void) => billingApi.dunningRun());
export const useAdjust = () =>
  useAction(({ tenantId, id, body }: { tenantId: UUID; id: UUID; body: CorrectionInput }) => billingApi.adjust(tenantId, id, body));
export const useManualPayment = () =>
  useAction(({ tenantId, id, amount, reference }: { tenantId: UUID; id: UUID; amount: number; reference: string }) =>
    billingApi.manualPayment(tenantId, id, amount, reference),
  );
export const useImportStatement = () => useAction((body: StatementInput) => billingApi.importStatement(body));
