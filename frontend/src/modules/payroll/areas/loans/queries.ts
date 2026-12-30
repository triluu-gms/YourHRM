import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { loansApi, type CreateLoanBody, type InterestTermBody, type LoanFilter, type OrderAction, type OrderBody } from './api';

/** Loans and deduction orders hang under `['pay', 'loans']`. */
export const loanKeys = {
  all: ['pay', 'loans'] as const,
  list: (f: LoanFilter) => ['pay', 'loans', 'list', f] as const,
  one: (id: UUID) => ['pay', 'loans', 'one', id] as const,
  balance: (employmentId: UUID) => ['pay', 'loans', 'balance', employmentId] as const,
  orders: (f: LoanFilter) => ['pay', 'loans', 'orders', f] as const,
  order: (id: UUID) => ['pay', 'loans', 'order', id] as const,
};

/** Both lists need a legal entity or an employee (`employment-or-legal-entity-required`). */
const filtered = (f: LoanFilter) => !!(f.legalEntityId || f.employmentId);

export const useLoans = (f: LoanFilter) => useQuery({ queryKey: loanKeys.list(f), queryFn: () => loansApi.list(f), enabled: filtered(f) });
export const useLoan = (id: UUID | null) => useQuery({ queryKey: loanKeys.one(id ?? ''), queryFn: () => loansApi.get(id as UUID), enabled: !!id });
export const useLoanBalance = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: loanKeys.balance(employmentId ?? ''), queryFn: () => loansApi.balance(employmentId as UUID), enabled: !!employmentId });
export const useOrders = (f: LoanFilter) => useQuery({ queryKey: loanKeys.orders(f), queryFn: () => loansApi.orders(f), enabled: filtered(f) });
export const useOrder = (id: UUID | null) => useQuery({ queryKey: loanKeys.order(id ?? ''), queryFn: () => loansApi.order(id as UUID), enabled: !!id });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: loanKeys.all }) });
}

// BR-PAY-091 P2 (Dev4 pay-p2)
export const useLoanInterest = (id: UUID) => useQuery({ queryKey: [...loanKeys.one(id), 'interest'], queryFn: () => loansApi.interest(id) });
export const useSetInterest = (id: UUID) => useInvalidating((b: InterestTermBody) => loansApi.setInterest(id, b));
export const useRemoveInterest = (id: UUID) => useInvalidating(() => loansApi.removeInterest(id));

export const useCreateLoan = () => useInvalidating((b: CreateLoanBody) => loansApi.create(b));

/** Every lifecycle action of one loan; the caller passes the version it shows. */
export function useLoanActions(id: UUID) {
  return {
    submit: useInvalidating((version: number) => loansApi.submit(id, version)),
    cancel: useInvalidating((version: number) => loansApi.cancel(id, version)),
    pause: useInvalidating((b: { fromMonth: ISODate; reason: string; version: number }) => loansApi.pause(id, b)),
    resume: useInvalidating((b: { fromMonth: ISODate; version: number }) => loansApi.resume(id, b)),
    repay: useInvalidating((b: { amount: number; date: ISODate; note?: string | null; version: number }) => loansApi.repay(id, b)),
    writeOff: useInvalidating((b: { reason: string; version: number }) => loansApi.writeOff(id, b)),
  };
}

export const useSaveOrder = () => useInvalidating((a: { id?: UUID; body: OrderBody }) => (a.id ? loansApi.updateOrder(a.id, a.body) : loansApi.createOrder(a.body)));
export const useOrderAction = () => useInvalidating((a: { id: UUID; action: OrderAction; version: number }) => loansApi.actOrder(a.id, a.action, a.version));
