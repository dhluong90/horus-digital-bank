import { useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, call, newKey, type Schemas } from './client';

export type RepairCase = Schemas['RepairCase'];
export type RepairCaseDetail = Schemas['RepairCaseDetail'];
export type BankLimitChange = Schemas['BankLimitChange'];
export type KillSwitchChange = Schemas['KillSwitchChange'];
export type PaymentBlock = Schemas['PaymentBlock'];
export type OperatorRecall = Schemas['OperatorRecall'];
export type MatchRun = Schemas['MatchRun'];
export type MatchItem = Schemas['MatchItem'];
export type PrepareRepair = Schemas['PrepareRepair'];


/** One Idempotency-Key per intent: the same key is used for a retry, a new one after success. */
export function useIntentKey() {
  const ref = useRef<string | null>(null);
  return {
    key: () => (ref.current ??= newKey()),
    done: () => {
      ref.current = null;
    },
  };
}

// ---------------------------------------------------------------- repair

export function useRepairCases(status?: 'OPEN' | 'AWAITING_APPROVAL' | 'DONE', enabled = true) {
  return useQuery({
    queryKey: ['repair', 'list', status ?? 'all'],
    enabled,
    queryFn: () => call(api().GET('/api/v1/repair-cases', { params: { query: { ...(status ? { status } : {}), limit: 100 } } })),
  });
}

export function useRepairCase(caseId: string | undefined) {
  return useQuery({
    queryKey: ['repair', 'case', caseId],
    enabled: Boolean(caseId),
    queryFn: () => call(api().GET('/api/v1/repair-cases/{caseId}', { params: { path: { caseId: caseId ?? '' } } })),
  });
}

type RepairVerb = 'claim' | 'release' | 'checkHub' | 'prepare' | 'approve' | 'reject';
interface RepairVars {
  verb: RepairVerb;
  caseId: string;
  key: string;
  /** The version of the case that was read. A decision counts for that one only. */
  version?: number | undefined;
  prepare?: PrepareRepair;
  note?: string;
  reason?: string;
}

function runRepair(v: RepairVars): Promise<unknown> {
  const path = { caseId: v.caseId };
  const h = { 'Idempotency-Key': v.key };
  const read = { ...h, ...(v.version === undefined ? {} : { 'If-Match': `"${v.version}"` }) };
  switch (v.verb) {
    case 'claim':
      return call(api().POST('/api/v1/repair-cases/{caseId}:claim', { params: { path, header: h } }));
    case 'release':
      return call(api().POST('/api/v1/repair-cases/{caseId}:release-lease', { params: { path, header: h } }));
    case 'checkHub':
      return call(api().POST('/api/v1/repair-cases/{caseId}:check-hub', { params: { path, header: h } }));
    case 'prepare':
      return call(api().POST('/api/v1/repair-cases/{caseId}:prepare', { params: { path, header: h }, body: v.prepare as PrepareRepair }));
    case 'approve':
      return call(api().POST('/api/v1/repair-cases/{caseId}:approve', { params: { path, header: read }, body: v.note ? { note: v.note } : {} }));
    case 'reject':
      return call(api().POST('/api/v1/repair-cases/{caseId}:reject', { params: { path, header: read }, body: { reason: v.reason ?? '' } }));
  }
}

export function useRepairAction() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: runRepair,
    onSettled: () => {
      // Not awaited: a screen that was showing the item may unmount on the refetch, and its own callbacks must still run.
      void qc.invalidateQueries({ queryKey: ['repair'] });
    },
  });
}

// ---------------------------------------------------------------- M2 controls: caps, kill switches, blocks

type ChangeStatus = Schemas['BankLimitChangeStatus'];
export function useLimitChanges(status?: ChangeStatus, enabled = true) {
  return useQuery({
    queryKey: ['limits', 'changes', status ?? 'all'],
    enabled,
    queryFn: () => call(api().GET('/api/v1/bank-limit-changes', { params: { query: status ? { status } : {} } })),
  });
}
export function useLimitCaps(enabled = true) {
  return useQuery({ queryKey: ['limits', 'caps'], enabled, queryFn: () => call(api().GET('/api/v1/bank-limit-caps', {})) });
}
export function useKillSwitchChanges(status?: ChangeStatus, enabled = true) {
  return useQuery({
    queryKey: ['switches', 'changes', status ?? 'all'],
    enabled,
    queryFn: () => call(api().GET('/api/v1/kill-switch-changes', { params: { query: status ? { status } : {} } })),
  });
}
export function useKillSwitches(enabled = true) {
  return useQuery({ queryKey: ['switches', 'current'], enabled, queryFn: () => call(api().GET('/api/v1/kill-switches', {})) });
}
export function usePaymentBlocks(enabled = true, status?: readonly Schemas['BlockStatus'][]) {
  return useQuery({
    queryKey: ['blocks', 'list', status?.join(',') ?? 'all'],
    enabled,
    queryFn: () => call(api().GET('/api/v1/payment-blocks', { params: { query: status ? { status: [...status] } : {} }, querySerializer: { array: { style: 'form', explode: false } } })),
  });
}

/** One block by id: read again after another person changed it (409, 412). */
export function usePaymentBlock(blockId: string | undefined, enabled = true) {
  return useQuery({
    queryKey: ['blocks', 'one', blockId],
    enabled: enabled && Boolean(blockId),
    queryFn: () => call(api().GET('/api/v1/payment-blocks/{blockId}', { params: { path: { blockId: blockId ?? '' } } })),
  });
}

/** The masked name for a customer number. A 404, a 422 or a 503 is an ApiError the form reads. */
export function useCustomerLookup() {
  return useMutation({
    mutationFn: (number: string) => call(api().GET('/api/v1/payment-blocks/customers/{partyId}', { params: { path: { partyId: number } } })),
  });
}

/** Blocks one customer, for every payment type or one. Always the path with a number; the path without one is not used. */
export function useBlockCustomer() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { number: string; key: string; reason: string; paymentType?: string }) =>
      call(
        api().POST('/api/v1/payment-blocks/customers/{partyId}:block', {
          params: { path: { partyId: v.number }, header: { 'Idempotency-Key': v.key } },
          body: { reason: v.reason, ...(v.paymentType ? { paymentType: v.paymentType } : {}) },
        }),
      ),
    onSettled: () => void qc.invalidateQueries({ queryKey: ['blocks'] }),
  });
}

// ---------------------------------------------------------------- money back (operator side)

export function useRecallQueue(enabled = true) {
  return useQuery({
    queryKey: ['recalls', 'queue'],
    enabled,
    queryFn: () => call(api().GET('/api/v1/payment-recalls/queue', { params: { query: { status: 'REQUESTED' } } })),
  });
}

export function useRecallCase(recallId: string | undefined, enabled = true) {
  return useQuery({
    queryKey: ['recalls', 'case', recallId],
    enabled: enabled && Boolean(recallId),
    queryFn: () => call(api().GET('/api/v1/payment-recalls/{recallId}/case', { params: { path: { recallId: recallId ?? '' } } })),
  });
}

export function useDecideRecall() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { recallId: string; key: string; decision: 'approve' | 'reject'; reason?: string }) => {
      const params = { path: { recallId: v.recallId }, header: { 'Idempotency-Key': v.key } };
      return v.decision === 'approve'
        ? call(api().POST('/api/v1/payment-recalls/{recallId}:approve', { params, body: {} }))
        : call(api().POST('/api/v1/payment-recalls/{recallId}:reject', { params, body: { reason: v.reason ?? '' } }));
    },
    onSettled: () => void qc.invalidateQueries({ queryKey: ['recalls'] }),
  });
}

/** One control as the API has it now. The lists above hold only what waits, so this is how a screen reads what was decided. */
export function useControlNow(kind: ControlKind, id: string, enabled: boolean) {
  const limit = useQuery({
    queryKey: ['limits', 'change', id],
    enabled: enabled && kind === 'limit',
    queryFn: () => call(api().GET('/api/v1/bank-limit-changes/{changeId}', { params: { path: { changeId: id } } })),
  });
  const killSwitch = useQuery({
    queryKey: ['switches', 'change', id],
    enabled: enabled && kind === 'killSwitch',
    queryFn: () => call(api().GET('/api/v1/kill-switch-changes/{changeId}', { params: { path: { changeId: id } } })),
  });
  const block = useQuery({
    queryKey: ['blocks', 'one', id],
    enabled: enabled && kind === 'block',
    queryFn: () => call(api().GET('/api/v1/payment-blocks/{blockId}', { params: { path: { blockId: id } } })),
  });
  const read = { limit, killSwitch, block }[kind];
  return { limit: limit.data, killSwitch: killSwitch.data, block: block.data, loading: read.isLoading, error: read.error };
}

export function useProposeLimit() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { key: string; body: Schemas['ProposeBankLimitChangeRequest'] }) =>
      call(api().POST('/api/v1/bank-limit-changes', { params: { header: { 'Idempotency-Key': v.key } }, body: v.body })),
    onSettled: () => void qc.invalidateQueries({ queryKey: ['limits'] }),
  });
}

export function useProposeKillSwitch() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { key: string; body: Schemas['ProposeKillSwitchChangeRequest'] }) =>
      call(api().POST('/api/v1/kill-switch-changes', { params: { header: { 'Idempotency-Key': v.key } }, body: v.body })),
    onSettled: () => void qc.invalidateQueries({ queryKey: ['switches'] }),
  });
}

export type ControlKind = 'limit' | 'killSwitch' | 'block';
interface ControlDecision {
  kind: ControlKind;
  id: string;
  version: number;
  key: string;
  decision: 'approve' | 'reject';
  reason?: string;
}

function decideControl(v: ControlDecision): Promise<unknown> {
  const ifMatch = `"${v.version}"`;
  const header = { 'Idempotency-Key': v.key, 'If-Match': ifMatch };
  const reason = v.reason ?? '';
  if (v.kind === 'limit') {
    const path = { changeId: v.id };
    return v.decision === 'approve'
      ? call(api().POST('/api/v1/bank-limit-changes/{changeId}:approve', { params: { path, header } }))
      : call(api().POST('/api/v1/bank-limit-changes/{changeId}:reject', { params: { path, header }, body: { reason } }));
  }
  if (v.kind === 'killSwitch') {
    const path = { changeId: v.id };
    return v.decision === 'approve'
      ? call(api().POST('/api/v1/kill-switch-changes/{changeId}:approve', { params: { path, header } }))
      : call(api().POST('/api/v1/kill-switch-changes/{changeId}:reject', { params: { path, header }, body: { reason } }));
  }
  const path = { blockId: v.id };
  // A block has no reject: the second person either approves it or lifts it with a reason.
  return v.decision === 'approve'
    ? call(api().POST('/api/v1/payment-blocks/{blockId}:approve', { params: { path, header } }))
    : call(api().POST('/api/v1/payment-blocks/{blockId}:lift', { params: { path, header }, body: { reason } }));
}

export function useDecideControl() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: decideControl,
    onSettled: () => {
      for (const k of ['limits', 'switches', 'blocks']) void qc.invalidateQueries({ queryKey: [k] });
    },
  });
}

// ---------------------------------------------------------------- search, trace, evidence

export interface SearchParams {
  reference?: string;
  partyId?: string;
  status?: string;
}

export function useSearch(p: SearchParams | null) {
  return useQuery({
    queryKey: ['search', p],
    enabled: p !== null,
    queryFn: () => call(api().GET('/api/v1/ops/payments', { params: { query: { ...p, limit: 50 } } })),
  });
}

export function useTrace(paymentId: string | undefined) {
  return useQuery({
    queryKey: ['trace', paymentId],
    enabled: Boolean(paymentId),
    queryFn: () => call(api().GET('/api/v1/ops/payments/{paymentId}/trace', { params: { path: { paymentId: paymentId ?? '' } } })),
  });
}

export function useExportEvidence() {
  return useMutation({
    mutationFn: (v: { paymentId: string; key: string; reason: string; unmasked: boolean }) =>
      call(
        api().POST('/api/v1/ops/payments/{paymentId}:export-evidence', {
          params: { path: { paymentId: v.paymentId }, header: { 'Idempotency-Key': v.key } },
          body: { reason: v.reason, unmasked: v.unmasked },
        }),
      ),
  });
}

// ---------------------------------------------------------------- match

export function useMatchRuns(enabled = true) {
  return useQuery({ queryKey: ['match', 'runs'], enabled, queryFn: () => call(api().GET('/api/v1/ops/match-runs', { params: { query: { limit: 30 } } })) });
}

/** Days the daily timer gave up on (#734): shown on the match page as "did not run". */
export function useMissedMatchDays() {
  return useQuery({ queryKey: ['match', 'missed'], queryFn: () => call(api().GET('/api/v1/ops/match-days/missed', {})) });
}

export function useMatchItems(runId: string | undefined, needsWorkOnly: boolean) {
  return useQuery({
    queryKey: ['match', 'items', runId, needsWorkOnly],
    enabled: Boolean(runId),
    queryFn: () => call(api().GET('/api/v1/ops/match-runs/{runId}/items', { params: { path: { runId: runId ?? '' }, query: { needsWorkOnly, limit: 100 } } })),
  });
}

export function useOpenRepairFromMatch() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { itemId: string; key: string }) =>
      call(api().POST('/api/v1/ops/match-items/{itemId}:open-repair', { params: { path: { itemId: v.itemId }, header: { 'Idempotency-Key': v.key } } })),
    onSettled: () => {
      for (const k of ['match', 'repair']) void qc.invalidateQueries({ queryKey: [k] });
    },
  });
}

export function useOpenMoneyCaseFromMatch() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { itemId: string; key: string; note?: string }) =>
      call(
        api().POST('/api/v1/ops/match-items/{itemId}:open-money-case', {
          params: { path: { itemId: v.itemId }, header: { 'Idempotency-Key': v.key } },
          body: v.note ? { note: v.note } : {},
        }),
      ),
    onSettled: () => void qc.invalidateQueries({ queryKey: ['match'] }),
  });
}

export function useRunMatch() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { businessDate: string; key: string }) =>
      call(api().POST('/api/v1/ops/match-runs', { params: { header: { 'Idempotency-Key': v.key } }, body: { businessDate: v.businessDate } })),
    onSettled: () => void qc.invalidateQueries({ queryKey: ['match'] }),
  });
}
