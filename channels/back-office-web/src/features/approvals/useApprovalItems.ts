import { useSession } from '../../auth/AuthContext';
import { SCOPE } from '../../config';
import { useKillSwitchChanges, useLimitChanges, usePaymentBlocks, useRecallQueue, useRepairCases } from '../../api/queries';
import { blockItem, killSwitchItem, limitItem, recallItem, repairItem, sortOldestFirst, type ApprovalItem } from './model';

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
