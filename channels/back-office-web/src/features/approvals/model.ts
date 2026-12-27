import type { BankLimitChange, KillSwitchChange, OperatorRecall, PaymentBlock, RepairCase } from '../../api/queries';
import type { Schemas } from '../../api/client';
import { formatMoney } from '../../money';
import { t, type MessageKey } from '../../i18n';
import { customerLabel, limitTypeWord, word } from '../../labels';
import { SCOPE } from '../../config';
import { formatWhenInline } from '../../time';
import type { DiffRowData } from '../../components/parts';

export type ApprovalKind = 'repair' | 'limit' | 'killSwitch' | 'block' | 'recall';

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
  recall?: OperatorRecall;
  /** The customer the request is about, for the check that an operator does not answer their own payment. */
  partyId?: string | undefined;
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
    preparerFallback: t('who.maker'),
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
    title: t('approvals.limitTitle', { type: limitTypeWord(c.limitType), channel: word('channel', c.channel) }),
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

/** The customer of a block: the masked name when the API sent one, else the last digits of the number; never the whole id. */
export function blockedCustomer(b: PaymentBlock): string {
  if (!b.partyId) return t('blocks.everyCustomer');
  return b.partyNameMasked ?? customerLabel(b.partyId);
}

/** The blocked payment type, or undefined for a block on every type. `paymentType` alone is not enough: the API has no listed name for some. */
export function blockedType(b: PaymentBlock): string | undefined {
  const type = b.orderPaymentType ?? b.paymentType;
  return type ? word('paymentType', type) : undefined;
}

export function blockItem(b: PaymentBlock): ApprovalItem {
  const who = blockedCustomer(b);
  const type = blockedType(b);
  return {
    key: `block:${b.blockId}`,
    kind: 'block',
    id: b.blockId,
    title: type ? t('approvals.blockTypeTitle', { who, type }) : t('approvals.blockTitle', { who }),
    typeLabel: t('approvals.type.block'),
    preparedBy: b.createdBy,
    preparedByName: b.createdByName,
    preparedAt: b.createdAt,
    preparerFallback: t('who.maker'),
    decideScope: SCOPE.check,
    version: b.version,
    block: b,
    partyId: b.partyId,
  };
}

/** The payee for a sentence: the masked name, or "the payee" when the payment keeps no name. */
export function recallPayee(r: OperatorRecall): string {
  return r.creditorNameMasked || t('recall.thePayee');
}

/** The amount and who was paid. The amount shows with or without a name, and a missing name is said in words. */
export function recallPayment(r: OperatorRecall): string {
  const payee = r.creditorNameMasked;
  if (!r.amount) return payee || t('recall.noName');
  const amount = formatMoney(r.amount);
  return payee ? t('recall.paymentValue', { amount, payee }) : t('recall.paymentNoName', { amount });
}

function recallTitle(r: OperatorRecall): string {
  if (!r.amount) return t('approvals.recallTitle');
  const amount = formatMoney(r.amount);
  return r.creditorNameMasked ? t('approvals.recallRow', { amount, payee: r.creditorNameMasked }) : t('approvals.recallRowNoName', { amount });
}

export function recallItem(r: OperatorRecall): ApprovalItem {
  return {
    key: `recall:${r.recallId}`,
    kind: 'recall',
    id: r.recallId,
    title: recallTitle(r),
    typeLabel: t('approvals.type.recall'),
    preparedBy: '',
    preparedByName: undefined,
    preparedAt: r.requestedAt ?? '',
    preparerFallback: r.partyId ? customerLabel(r.partyId) : t('who.colleague'),
    decideScope: SCOPE.recall,
    version: undefined,
    recall: r,
    partyId: r.partyId,
  };
}

/** The sentence after an answer, by the status the API returns for the case. `payee` is the masked name or a plain word. */
export function recallAnswerSentence(status: OperatorRecall['status'], payee: string): string {
  return t(`recall.done.${status}` as MessageKey, { payee });
}

/** Whether the request is the caller's own: they made it, or the token links them to the customer it is about. */
export function isOwn(item: ApprovalItem, me: { subject: string; linkedCustomers: readonly string[] }): boolean {
  if (item.preparedBy !== '' && item.preparedBy === me.subject) return true;
  return item.partyId !== undefined && me.linkedCustomers.includes(item.partyId);
}

export function sortOldestFirst(items: readonly ApprovalItem[]): ApprovalItem[] {
  return [...items].sort((a, b) => a.preparedAt.localeCompare(b.preparedAt));
}

const NONE = '—';

/** The caps in force, as the API reports them, keyed by limit type and channel. */
/** "Pay Anyone, Web": the payment type and the channel a cap is for, so two caps of one type never read alike. */
export function appliesTo(cap: { limitType: string; channel: string }): string {
  return t('limits.appliesTo', { type: limitTypeWord(cap.limitType), channel: word('channel', cap.channel) });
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

/** The stops in force for the type of this change, newest first: approving a resume lifts them all, a new stop joins them. */
export function stopsInForce(change: KillSwitchChange, current: readonly Schemas['KillSwitch'][]): Schemas['KillSwitchStop'][] {
  return current.find((s) => s.paymentType === change.paymentType)?.stops ?? [];
}

/** Whether the stops in force are others than the ones this resume was asked for; the API then refuses to approve it. */
export function stopsChanged(change: KillSwitchChange, current: readonly Schemas['KillSwitch'][]): boolean {
  if (change.killSwitch) return false;
  const asked = change.liftsChangeIds ?? [];
  const now = stopsInForce(change, current);
  return now.length !== asked.length || now.some((s) => !asked.includes(s.changeId));
}

export function blockDiff(block: PaymentBlock): DiffRowData[] {
  const who = blockedCustomer(block);
  const type = blockedType(block) ?? t('approvals.allTypes');
  return [
    { label: t('diff.block'), before: t('diff.blockLapses', { when: formatWhenInline(block.expiresAt) }), after: t('diff.blockStays') },
    { label: t('diff.appliesTo'), before: who, after: who },
    { label: t('limits.colType'), before: type, after: type },
  ];
}

/** What lifting this block does. Another block on the same customer stays in force, so the screen must not promise that payments run again. */
export function liftHint(block: PaymentBlock, blocks: readonly PaymentBlock[], now: Date): string {
  const type = (b: PaymentBlock) => b.orderPaymentType ?? b.paymentType;
  const meets = (a: string | undefined, b: string | undefined) => !a || !b || a === b;
  const active = (b: PaymentBlock) => b.status === 'APPROVED' || (b.status === 'PENDING_APPROVAL' && new Date(b.expiresAt) > now);
  const other = blocks.some((b) => b.blockId !== block.blockId && active(b) && meets(b.partyId, block.partyId) && meets(type(b), type(block)));
  if (other) return t('approvals.liftHintOther');
  return t('approvals.liftHint');
}

/** Whether approving stops payments: a switch off or a block. The approver is then told what keeps running. */
export function stopsPayments(item: ApprovalItem): boolean {
  return item.kind === 'block' || item.killSwitch?.killSwitch === true;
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
