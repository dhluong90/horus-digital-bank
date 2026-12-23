import type { BankLimitChange, KillSwitchChange, PaymentBlock, RepairCase } from '../../api/queries';
import type { Schemas } from '../../api/client';
import { formatMoney } from '../../money';
import { t } from '../../i18n';
import { customerLabel, word } from '../../labels';
import { SCOPE } from '../../config';
import { formatWhen } from '../../time';
import type { DiffRowData } from '../../components/parts';

export type ApprovalKind = 'repair' | 'limit' | 'killSwitch' | 'block';

export interface ApprovalItem {
  key: string;
  kind: ApprovalKind;
  id: string;
  title: string;
  typeLabel: string;
  preparedBy: string;
  preparedByName: string | undefined;
  preparedAt: string;
  /** What to call the preparer when the API sends an id and no name. */
  preparerFallback: string;
  /** The scope the API wants from whoever decides. */
  decideScope: string;
  version: number | undefined;
  repair?: RepairCase;
  limit?: BankLimitChange;
  killSwitch?: KillSwitchChange;
  block?: PaymentBlock;
}

export function repairItem(c: RepairCase): ApprovalItem {
  return {
    key: `repair:${c.caseId}`,
    kind: 'repair',
    id: c.caseId,
    title: t('approvals.repairTitle', { action: word('repair.action', c.preparedAction), ref: c.paymentId }),
    typeLabel: t('approvals.type.repair'),
    preparedBy: c.preparedBy ?? '',
    preparedByName: c.preparedByName,
    preparedAt: c.preparedAt ?? c.openedAt,
    preparerFallback: t('who.colleague'),
    decideScope: SCOPE.check,
    version: undefined,
    repair: c,
  };
}

export function limitItem(c: BankLimitChange): ApprovalItem {
  return {
    key: `limit:${c.changeId}`,
    kind: 'limit',
    id: c.changeId,
    title: t('approvals.limitTitle', { type: word('paymentType', c.limitType), channel: word('channel', c.channel) }),
    typeLabel: t('approvals.type.limit'),
    preparedBy: c.proposedBy,
    preparedByName: undefined,
    preparedAt: c.proposedAt,
    preparerFallback: t('who.maker'),
    decideScope: SCOPE.operator,
    version: c.version,
    limit: c,
  };
}

export function killSwitchItem(c: KillSwitchChange): ApprovalItem {
  return {
    key: `killSwitch:${c.changeId}`,
    kind: 'killSwitch',
    id: c.changeId,
    title: t(c.killSwitch ? 'approvals.switchOnTitle' : 'approvals.switchOffTitle', { type: word('paymentType', c.paymentType) }),
    typeLabel: t('approvals.type.killSwitch'),
    preparedBy: c.proposedBy,
    preparedByName: undefined,
    preparedAt: c.proposedAt,
    preparerFallback: t('who.maker'),
    decideScope: SCOPE.operator,
    version: c.version,
    killSwitch: c,
  };
}

export function blockItem(b: PaymentBlock): ApprovalItem {
  const who = b.partyId ? customerLabel(b.partyId) : word('paymentType', b.paymentType);
  return {
    key: `block:${b.blockId}`,
    kind: 'block',
    id: b.blockId,
    title: t('approvals.blockTitle', { who }),
    typeLabel: t('approvals.type.block'),
    preparedBy: b.createdBy,
    preparedByName: undefined,
    preparedAt: b.createdAt,
    preparerFallback: t('who.maker'),
    decideScope: SCOPE.write,
    version: b.version,
    block: b,
  };
}

export function sortOldestFirst(items: readonly ApprovalItem[]): ApprovalItem[] {
  return [...items].sort((a, b) => a.preparedAt.localeCompare(b.preparedAt));
}

const NONE = '—';

/** The caps in force, as the API reports them, keyed by limit type and channel. */
/** "Pay Anyone, Web": the payment type and the channel a cap is for, so two caps of one type never read alike. */
export function appliesTo(cap: { limitType: string; channel: string }): string {
  return t('limits.appliesTo', { type: word('paymentType', cap.limitType), channel: word('channel', cap.channel) });
}

export function limitDiff(change: BankLimitChange, caps: readonly Schemas['BankLimitCap'][]): DiffRowData[] {
  const now = caps.find((c) => c.limitType === change.limitType && c.channel === change.channel);
  return [
    { label: t('diff.daily'), before: now ? formatMoney(now.dailyLimit) : t('diff.noCap'), after: formatMoney(change.dailyLimit) },
    { label: t('diff.perPayment'), before: now ? formatMoney(now.perPaymentLimit) : t('diff.noCap'), after: formatMoney(change.perPaymentLimit) },
    { label: t('diff.appliesTo'), before: appliesTo(change), after: appliesTo(change) },
    { label: t('diff.starts'), before: NONE, after: t('diff.atOnce') },
  ];
}

export function killSwitchDiff(change: KillSwitchChange, current: readonly Schemas['KillSwitch'][]): DiffRowData[] {
  const now = current.find((s) => s.paymentType === change.paymentType)?.killSwitch ?? false;
  const state = (on: boolean) => t(on ? 'diff.switchStopped' : 'diff.switchRunning');
  return [
    { label: word('paymentType', change.paymentType), before: state(now), after: state(change.killSwitch) },
    { label: t('diff.starts'), before: NONE, after: t('diff.atOnce') },
  ];
}

export function blockDiff(block: PaymentBlock): DiffRowData[] {
  const appliesTo = block.partyId ? customerLabel(block.partyId) : word('paymentType', block.paymentType);
  return [
    { label: t('diff.block'), before: t('diff.blockLapses', { when: formatWhen(block.expiresAt) }), after: t('diff.blockStays') },
    { label: t('diff.appliesTo'), before: appliesTo, after: appliesTo },
  ];
}

export function repairDiff(c: RepairCase, hub: Schemas['RepairHubCheck'] | undefined): DiffRowData[] {
  const action = c.preparedAction;
  const amount = formatMoney(c.amount);
  const hubText = hub ? `${hub.hubReference ? `${hub.hubReference}, ` : ''}${word('hub.status', hub.hubStatus)}` : NONE;
  switch (action) {
    case 'RESOLVE_SETTLED':
      return [
        { label: t('diff.status'), before: t('diff.unknown'), after: t('diff.settled') },
        { label: t('diff.moneyAside'), before: t('diff.held', { amount }), after: t('diff.spent') },
        { label: t('diff.hubResponse'), before: t('diff.none'), after: hubText },
        { label: t('diff.customerTold'), before: t('diff.nothingYet'), after: t('diff.arrivedAlert', { amount }) },
        { label: t('diff.resent'), before: NONE, after: t('diff.never') },
      ];
    case 'RESOLVE_FAILED':
      return [
        { label: t('diff.status'), before: t('diff.unknown'), after: t('diff.failed') },
        { label: t('diff.moneyAside'), before: t('diff.held', { amount }), after: t('diff.released') },
        { label: t('diff.hubResponse'), before: t('diff.none'), after: hubText },
        { label: t('diff.customerTold'), before: t('diff.nothingYet'), after: t('diff.failedAlert') },
        { label: t('diff.resent'), before: NONE, after: t('diff.never') },
      ];
    case 'RELEASE':
      return [
        { label: t('diff.status'), before: t('diff.unknown'), after: t('diff.cancelled') },
        { label: t('diff.moneyAside'), before: t('diff.held', { amount }), after: t('diff.released') },
        { label: t('diff.resent'), before: NONE, after: t('diff.never') },
      ];
    case 'RAISE_MONEY_CASE':
      return [
        { label: t('diff.status'), before: t('diff.unknown'), after: t('diff.unknown') },
        { label: t('diff.moneyCase'), before: t('diff.none'), after: t('diff.moneyCaseRaised') },
        { label: t('diff.resent'), before: NONE, after: t('diff.never') },
      ];
    default:
      return [];
  }
}
