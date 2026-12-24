import type { PrepareRepair } from '../../api/queries';

type Action = PrepareRepair['action'];

/** The contract asks a reason code with these two actions; the codes themselves come from the case detail (`failedReasons`). */
const NEEDS_REASON: ReadonlySet<Action> = new Set(['RESOLVE_FAILED', 'RELEASE']);

/** The body of `:prepare`: a reason only with an action that takes one, a note only when written, the latest hub check when there is one. */
export function prepareBody(action: Action, reasonCode: string, note: string, hubCheckId: string | undefined): PrepareRepair {
  return {
    action,
    ...(NEEDS_REASON.has(action) && reasonCode ? { reasonCode } : {}),
    ...(note.trim() ? { note: note.trim() } : {}),
    ...(hubCheckId ? { hubCheckId } : {}),
  };
}

/** Send is possible once an action is picked and, for an action that takes one, a reason too. */
export function canSend(action: Action | null, reasonCode: string): boolean {
  if (!action) return false;
  return !NEEDS_REASON.has(action) || reasonCode !== '';
}

export function needsReason(action: Action): boolean {
  return NEEDS_REASON.has(action);
}
