import { useSession } from '../../auth/AuthContext';
import { opensArea } from '../../auth/token';
import { SCOPE, type AreaId } from '../../config';
import { useMatchRuns, useRepairCases } from '../../api/queries';
import { useApprovalItems } from '../approvals/useApprovalItems';

/** What needs a person in the latest match run: lines that differ, or exist on one side only. */
export function needsWorkOf(run: { mismatched: number; hubOnly: number; oursOnlyExceptions: number }): number {
  return run.mismatched + run.hubOnly + run.oursOnlyExceptions;
}

export interface QueueCounts {
  repair: number | undefined;
  approvals: number | undefined;
  match: number | undefined;
  latestRunDay: string | undefined;
}

export function useQueueCounts(): QueueCounts {
  const s = useSession();
  const ops = s.scopes.has(SCOPE.make) || s.scopes.has(SCOPE.check);
  const repair = useRepairCases('OPEN', ops);
  const runs = useMatchRuns(s.scopes.has(SCOPE.read));
  const approvals = useApprovalItems();
  const run = runs.data?.data[0];
  return {
    repair: ops && repair.data ? repair.data.data.length : undefined,
    approvals: !opensArea(s, 'approvals') || approvals.loading || approvals.error ? undefined : approvals.items.length,
    match: run ? needsWorkOf(run) : undefined,
    latestRunDay: run?.businessDate,
  };
}

export function useNavCounts(): Partial<Record<AreaId, number>> {
  const c = useQueueCounts();
  return {
    ...(c.repair !== undefined ? { repair: c.repair } : {}),
    ...(c.approvals !== undefined ? { approvals: c.approvals } : {}),
    ...(c.match !== undefined ? { match: c.match } : {}),
  };
}
