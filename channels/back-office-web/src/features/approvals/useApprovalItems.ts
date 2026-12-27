import { ApiError } from '../../api/client';
import { useSession } from '../../auth/AuthContext';
import { SCOPE } from '../../config';
import { t } from '../../i18n';
import { type ControlKind, useControlNow, useKillSwitchChanges, useLimitChanges, usePaymentBlocks, useRecallCase, useRecallQueue, useRepairCase, useRepairCases } from '../../api/queries';
import { blockItem, killSwitchItem, lastSentBack, limitItem, recallItem, repairItem, sortOldestFirst, type ApprovalItem, type Outcome } from './model';

/** Every request waiting for a second person, from the five sources the caller's scopes open. */
export function useApprovalItems(): { items: ApprovalItem[]; loading: boolean; error: unknown } {
  const s = useSession();
  const ops = s.scopes.has(SCOPE.make) || s.scopes.has(SCOPE.check);
  const operator = s.scopes.has(SCOPE.operator);
  const repair = useRepairCases('AWAITING_APPROVAL', ops);
  const limits = useLimitChanges('PENDING_APPROVAL', operator);
  const switches = useKillSwitchChanges('PENDING_APPROVAL', operator);
  const blocks = usePaymentBlocks(operator);
  const recalls = useRecallQueue(s.scopes.has(SCOPE.recall) && ops);
  const items = sortOldestFirst([
    ...(repair.data?.data ?? []).map(repairItem),
    ...(limits.data?.data ?? []).map(limitItem),
    ...(switches.data?.data ?? []).map(killSwitchItem),
    ...(blocks.data?.data ?? []).filter((b) => b.status === 'PENDING_APPROVAL').map(blockItem),
    ...(recalls.data?.data ?? []).map(recallItem),
  ]);
  const loading = [repair, limits, switches, blocks, recalls].some((q) => q.isLoading);
  const error = [repair, limits, switches, blocks, recalls].map((q) => q.error).find(Boolean);
  return { items, loading, error };
}

const CONTROLS: readonly string[] = ['limit', 'killSwitch', 'block'] satisfies ControlKind[];

interface NamedRequest {
  /** The request as it is now: waiting, or with how it ended. Missing with no error means there is no such request. */
  item: ApprovalItem | undefined;
  /** A repair that was sent back: it is in the repair queue again, so what was asked is gone. */
  sentBack: (Outcome & { paymentId: string }) | undefined;
  loading: boolean;
  error: unknown;
}

/** The request an address names, read by id: an old link names one that no list of waiting requests has. */
export function useNamedRequest(kind: string | undefined, id: string | undefined, enabled: boolean): NamedRequest {
  const control = enabled && kind !== undefined && CONTROLS.includes(kind);
  const now = useControlNow(control ? (kind as ControlKind) : 'limit', id ?? '', control);
  const repair = useRepairCase(enabled && kind === 'repair' ? id : undefined);
  const recall = useRecallCase(id, enabled && kind === 'recall');
  const c = repair.data?.repairCase;
  const asked = c && c.status !== 'OPEN' ? repairItem(c) : undefined;
  const back = repair.data && lastSentBack(repair.data);
  const error = now.error ?? repair.error ?? recall.error;
  return {
    item: (now.limit && limitItem(now.limit)) ?? (now.killSwitch && killSwitchItem(now.killSwitch)) ?? (now.block && blockItem(now.block)) ?? (recall.data && recallItem(recall.data)) ?? (asked && (c?.preparedAction ? asked : { ...asked, title: t('approvals.repairOf', { ref: c?.paymentId ?? '' }) })),
    sentBack: c && back ? { ...back, paymentId: c.paymentId } : undefined,
    loading: now.loading || repair.isLoading || recall.isLoading,
    error: error instanceof ApiError && error.status === 404 ? undefined : error,
  };
}
