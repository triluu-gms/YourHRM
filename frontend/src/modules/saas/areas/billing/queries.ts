import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { billingApi, type ChangeInput } from './api';

/** Tenant billing data hangs under `['saas', 'billing']`. */
export const billingKeys = {
  all: ['saas', 'billing'] as const,
  subscription: () => ['saas', 'billing', 'subscription'] as const,
  usage: (month: string) => ['saas', 'billing', 'usage', month] as const,
  invoices: () => ['saas', 'billing', 'invoices'] as const,
  invoice: (id: UUID) => ['saas', 'billing', 'invoice', id] as const,
  payments: () => ['saas', 'billing', 'payments'] as const,
  credits: () => ['saas', 'billing', 'credits'] as const,
  trial: () => ['saas', 'billing', 'trial'] as const,
  overdue: () => ['saas', 'billing', 'overdue'] as const,
  transfers: () => ['saas', 'billing', 'transfers'] as const,
};

function useAction<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: billingKeys.all }) });
}

export const useSubscription = () => useQuery({ queryKey: billingKeys.subscription(), queryFn: billingApi.subscription });
export const usePreview = () => useMutation({ mutationFn: (body: ChangeInput) => billingApi.preview(body) });
export const useChangePlan = () => useAction((body: ChangeInput) => billingApi.change(body));
export const useRedeem = () => useAction((code: string) => billingApi.redeem(code));
export const useUsage = (month: string) => useQuery({ queryKey: billingKeys.usage(month), queryFn: () => billingApi.usage(month) });
export const useInvoices = () => useQuery({ queryKey: billingKeys.invoices(), queryFn: billingApi.invoices });
export const useInvoice = (id: UUID | undefined) =>
  useQuery({ queryKey: billingKeys.invoice(id ?? ''), queryFn: () => billingApi.invoice(id as UUID), enabled: !!id });
export const usePay = () => useMutation({ mutationFn: ({ id, returnUrl }: { id: UUID; returnUrl: string }) => billingApi.pay(id, returnUrl) });
export const usePayments = () => useQuery({ queryKey: billingKeys.payments(), queryFn: billingApi.payments });
export const useCredits = () => useQuery({ queryKey: billingKeys.credits(), queryFn: billingApi.credits });
export const useTrial = (enabled = true) => useQuery({ queryKey: billingKeys.trial(), queryFn: async () => (await billingApi.trial()) ?? null, enabled, staleTime: 5 * 60_000 });
export const useOverdue = (enabled = true) => useQuery({ queryKey: billingKeys.overdue(), queryFn: async () => (await billingApi.overdue()) ?? null, enabled, staleTime: 5 * 60_000 });
export const useRemoveSampleData = () => useAction((_: void) => billingApi.removeSampleData());

export const useTransfers = (enabled = true) => useQuery({ queryKey: billingKeys.transfers(), queryFn: billingApi.transfers, enabled, staleTime: 60_000 });
export const useStartTransfer = () =>
  useAction(({ toUserAccountId, reason }: { toUserAccountId: UUID; reason: string }) => billingApi.startTransfer(toUserAccountId, reason));
export const useCancelTransfer = () => useAction((id: UUID) => billingApi.cancelTransfer(id));
export const useAcceptTransfer = () => useAction((id: UUID) => billingApi.acceptTransfer(id));
