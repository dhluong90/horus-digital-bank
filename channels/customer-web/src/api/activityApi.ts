import { FRESH_MS } from './queries';
import { useInfiniteQuery, useMutation, useQuery } from '@tanstack/react-query';
import { ApiError, paymentsApi, toApiError } from './client';
import type { Money } from './types';

// Activity, alerts, receipts and recall (#318 to #322, M4). The contract passes payments' answers through, so each read is
// parsed here and anything malformed is left out rather than shown.

export interface Progress {
  headline: string;
  detail: string;
}

export interface ActPayment {
  paymentId: string;
  status: string;
  pending: boolean;
  paymentType?: string;
  /** The bank's own name of a type it added by configuration (#682). */
  paymentTypeName?: string;
  payeeName?: string;
  reference?: string;
  amount?: Money;
  createdAt?: string;
  settledAt?: string;
  /** Only a transfer between two of the customer's own accounts names them. */
  fromAccountId?: string;
  toAccountId?: string;
  progress: Progress;
}

export interface ActEntry {
  entryId: string;
  direction: 'DEBIT' | 'CREDIT';
  amount: Money;
  entryType?: string;
  bookingDate?: string;
  postedAt?: string;
  reference?: string;
  counterpartyNameMasked?: string;
  description?: string;
  payment?: ActPayment;
}

/** A payment that was not sent, and where it stands in the list. */
export interface ActNotSent {
  at: string;
  payment: ActPayment;
}

export interface ActPage {
  entries: ActEntry[];
  notSent: ActNotSent[];
  inProgress: ActPayment[];
  nextCursor?: string;
  hasNext: boolean;
}

export type RecallStatus = 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'SENT' | 'ACCEPTED' | 'REFUSED';

export interface RecallCase {
  recallId: string;
  status: string;
  caseReference?: string;
  requestedAt?: string;
  /** When our team answered, whichever way. A request turned down shows only this. */
  decidedAt?: string;
  answeredAt?: string;
}

export interface Receipt {
  payment: ActPayment;
  fromAccountId?: string;
  hubReference?: string;
  bookingDate?: string;
  recall?: RecallCase;
  /** The server's answer to whether the customer may ask for it back now; absent when it did not say. */
  recallAllowed?: boolean;
}

export interface Alert {
  alertId: string;
  /** The contract's `topic` when there is one, else its `kind` (D-144). */
  kind: string;
  title: string;
  body: string;
  paymentId?: string;
  accountId?: string;
  amount?: Money;
  counterpartyNameMasked?: string;
  createdAt: string;
}

export interface AlertPage {
  alerts: Alert[];
  nextCursor?: string;
  hasNext: boolean;
}

export interface EntryDetail {
  entry: ActEntry;
  /** Free text from another person: shown as plain text, cut at 35 characters (D-115). */
  payerNote?: string;
}

type Raw = Record<string, unknown>;
const obj = (v: unknown): Raw | undefined => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Raw) : undefined);
const str = (v: unknown): string | undefined => (typeof v === 'string' && v !== '' ? v : undefined);

function money(v: unknown): Money | undefined {
  const m = obj(v);
  return m && typeof m['currency'] === 'string' && Number.isSafeInteger(m['amountMinor']) ? { currency: m['currency'], amountMinor: m['amountMinor'] as number } : undefined;
}

/** Only the defined fields: exactOptionalPropertyTypes forbids a key holding `undefined`. */
function only<T extends object>(o: { [K in keyof T]?: T[K] | undefined }): T {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined)) as T;
}

export function parsePayment(v: unknown): ActPayment | undefined {
  const p = obj(v);
  const paymentId = str(p?.['paymentId']);
  const status = str(p?.['status']);
  if (!p || !paymentId || !status) return undefined;
  const pr = obj(p['progress']);
  return only<ActPayment>({
    paymentId,
    status,
    pending: p['pending'] === true,
    paymentType: str(p['paymentType']),
    paymentTypeName: str(p['paymentTypeName']),
    payeeName: str(p['payeeName']),
    reference: str(p['reference']),
    amount: money(p['amount']),
    createdAt: str(p['createdAt']),
    settledAt: str(p['settledAt']),
    fromAccountId: str(p['fromAccountId']),
    toAccountId: str(p['toAccountId']),
    progress: { headline: str(pr?.['headline']) ?? '', detail: str(pr?.['detail']) ?? '' },
  });
}

export function parseEntry(v: unknown): ActEntry | undefined {
  const e = obj(v);
  const entryId = str(e?.['entryId']);
  const amount = money(e?.['amount']);
  const direction = e?.['direction'];
  if (!e || !entryId || !amount || (direction !== 'DEBIT' && direction !== 'CREDIT')) return undefined;
  return only<ActEntry>({
    entryId,
    direction,
    amount,
    entryType: str(e['entryType']),
    bookingDate: str(e['bookingDate']),
    postedAt: str(e['postedAt']),
    reference: str(e['reference']),
    counterpartyNameMasked: str(e['counterpartyNameMasked']),
    description: str(e['description']),
    payment: parsePayment(e['payment']),
  });
}

function list<T>(raw: unknown, one: (v: unknown) => T | undefined): T[] {
  return Array.isArray(raw) ? raw.map(one).filter((x): x is T => x !== undefined) : [];
}

function parseNotSent(v: unknown): ActNotSent | undefined {
  const n = obj(v);
  const at = str(n?.['at']);
  const payment = parsePayment(n?.['payment']);
  return at && payment && !Number.isNaN(Date.parse(at)) ? { at, payment } : undefined;
}

export function parseActivity(raw: unknown): ActPage {
  const r = obj(raw);
  return only<ActPage>({
    entries: list(r?.['data'], parseEntry),
    inProgress: list(r?.['inProgress'], parsePayment),
    notSent: list(r?.['notSent'], parseNotSent),
    nextCursor: r?.['hasNext'] === true ? str(r['nextCursor']) : undefined,
    hasNext: r?.['hasNext'] === true && str(r['nextCursor']) !== undefined,
  });
}

export function parseRecall(v: unknown): RecallCase | undefined {
  const r = obj(v);
  const recallId = str(r?.['recallId']);
  const status = str(r?.['status']);
  if (!r || !recallId || !status) return undefined;
  return only<RecallCase>({ recallId, status, caseReference: str(r['caseReference']), requestedAt: str(r['requestedAt']), decidedAt: str(r['decidedAt']), answeredAt: str(r['answeredAt']) });
}

const allowed = (v: unknown): boolean | undefined => {
  const a = obj(v)?.['allowed'];
  return typeof a === 'boolean' ? a : undefined;
};

export function parseReceipt(raw: unknown): Receipt | undefined {
  const r = obj(raw);
  const payment = parsePayment(r?.['payment']);
  if (!r || !payment) return undefined;
  return only<Receipt>({ payment, fromAccountId: str(r['fromAccountId']), hubReference: str(r['hubReference']), bookingDate: str(r['bookingDate']), recall: parseRecall(r['recall']), recallAllowed: allowed(r['recallOptions']) });
}

export function parseAlerts(raw: unknown): AlertPage {
  const r = obj(raw);
  const alerts = list(r?.['data'], (v): Alert | undefined => {
    const a = obj(v);
    const alertId = str(a?.['alertId']);
    const createdAt = str(a?.['createdAt']);
    if (!a || !alertId || !createdAt || Number.isNaN(Date.parse(createdAt))) return undefined;
    return only<Alert>({
      alertId,
      kind: str(a['topic']) ?? str(a['kind']) ?? '',
      title: str(a['title']) ?? '',
      body: str(a['body']) ?? '',
      paymentId: str(a['paymentId']),
      accountId: str(a['accountId']),
      amount: money(a['amount']),
      counterpartyNameMasked: str(a['counterpartyNameMasked']),
      createdAt,
    });
  });
  return only<AlertPage>({ alerts, nextCursor: r?.['hasNext'] === true ? str(r['nextCursor']) : undefined, hasNext: r?.['hasNext'] === true && str(r['nextCursor']) !== undefined });
}

/** The payer's note is another person's text: plain, trimmed and cut at 35 characters even if a server sends more. */
export function payerNoteOf(raw: unknown): string | undefined {
  const n = str(raw)?.replace(/\s+/g, ' ').trim();
  return n ? Array.from(n).slice(0, 35).join('') : undefined;
}

export const activityKey = (accountId: string) => ['activity', accountId] as const;
export const alertsKey = ['payment-alerts'] as const;
export const receiptKey = (paymentId: string) => ['receipt', paymentId] as const;

/** One account's entries, 20 a page, 12 months back (the server sets both, D-116). The cursor is the server's. */
export function useAccountActivity(accountId: string) {
  return useInfiniteQuery<ActPage, ApiError, { pages: ActPage[] }, ReturnType<typeof activityKey>, string | null>({
    queryKey: activityKey(accountId),
    retry: false,
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    queryFn: async ({ pageParam }) => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/accounts/{accountId}/activity', {
        params: { path: { accountId }, ...(pageParam ? { query: { cursor: pageParam } } : {}) },
      });
      if (!data) throw toApiError(error, response.status);
      return parseActivity(data);
    },
  });
}

export function useAlerts() {
  return useInfiniteQuery<AlertPage, ApiError, { pages: AlertPage[] }, typeof alertsKey, string | null>({
    queryKey: alertsKey,
    retry: false,
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    queryFn: async ({ pageParam }) => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/alerts', { params: { ...(pageParam ? { query: { cursor: pageParam } } : {}) } });
      if (!data) throw toApiError(error, response.status);
      return parseAlerts(data);
    },
  });
}

/** When the request of the last answered read of each receipt left: a change told while the request was on its way is not in the answer. */
const askedAt = new Map<string, number>();
export const receiptAskedAt = (paymentId: string): number | undefined => askedAt.get(paymentId);

export function useReceipt(paymentId: string) {
  return useQuery<Receipt, ApiError>({
    queryKey: receiptKey(paymentId),
    staleTime: FRESH_MS,
    refetchOnWindowFocus: 'always',
    retry: false,
    queryFn: async () => {
      const asked = Date.now();
      const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}/receipt', { params: { path: { paymentId } } });
      const receipt = data ? parseReceipt(data) : undefined;
      if (!receipt) throw toApiError(error, response.status);
      askedAt.set(paymentId, asked);
      return receipt;
    },
  });
}

export function useRecallCase(paymentId: string, enabled: boolean) {
  return useQuery<RecallCase, ApiError>({
    queryKey: ['recall', paymentId],
    enabled,
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}/recall', { params: { path: { paymentId } } });
      const found = data ? parseRecall(data) : undefined;
      if (!found) throw toApiError(error, response.status);
      return found;
    },
  });
}

export function useEntryDetail(accountId: string, reference: string) {
  return useQuery<EntryDetail, ApiError>({
    queryKey: ['entry', accountId, reference],
    retry: false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/accounts/{accountId}/activity/entry', { params: { path: { accountId }, query: { reference } } });
      const raw = obj(data);
      const entry = parseEntry(raw?.['entry']);
      if (!raw || !entry) throw toApiError(error, response.status);
      return only<EntryDetail>({ entry, payerNote: payerNoteOf(raw['payerNote']) });
    },
  });
}

/** Asks for a payment back. The caller keeps one key per intent, so a repeat returns the first case. */
export function useRequestRecall(paymentId: string) {
  return useMutation<RecallCase, ApiError, { reason: string; evidence?: string; idempotencyKey: string }>({
    mutationFn: async ({ reason, evidence, idempotencyKey }) => {
      const { data, error, response } = await paymentsApi.POST('/v1/payments/{paymentId}/recall', {
        params: { path: { paymentId }, header: { 'Idempotency-Key': idempotencyKey } },
        body: { reason, ...(evidence ? { evidence } : {}) },
      });
      const made = data ? parseRecall(data) : undefined;
      if (!made) throw toApiError(error, response.status);
      return made;
    },
  });
}

/** The receipt as a plain-text file, for the customer to keep or share. */
export async function fetchReceiptText(paymentId: string): Promise<string> {
  const { data, error, response } = await paymentsApi.GET('/v1/payments/{paymentId}/receipt', {
    params: { path: { paymentId } },
    headers: { Accept: 'text/plain' },
    parseAs: 'text',
  });
  if (typeof data !== 'string') throw toApiError(error, response.status);
  return data;
}
