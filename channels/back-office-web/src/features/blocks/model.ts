import type { PaymentBlock } from '../../api/queries';
import { ApiError } from '../../api/client';
import { t } from '../../i18n';
import { customerLabel, word } from '../../labels';
import { blockedType } from '../approvals/model';

/** Waiting blocks first, the one that lapses soonest on top; then approved ones, newest first. */
export function sortBlocks(blocks: readonly PaymentBlock[]): PaymentBlock[] {
  const waiting = blocks.filter((b) => b.status === 'PENDING_APPROVAL').sort((a, b) => a.expiresAt.localeCompare(b.expiresAt));
  const approved = blocks.filter((b) => b.status === 'APPROVED').sort((a, b) => (b.approvedAt ?? b.createdAt).localeCompare(a.approvedAt ?? a.createdAt));
  return [...waiting, ...approved];
}

/** The first row of the customer column: the masked name, else the last digits of the number, else every customer. */
export interface CustomerCell {
  main: string;
  small: string | undefined;
}

export function customerCell(b: PaymentBlock): CustomerCell {
  // A block made before the update may have no number: it still stops every customer, and says so.
  if (!b.partyId) return { main: t('blocks.everyCustomer'), small: undefined };
  if (!b.partyNameMasked) return { main: customerLabel(b.partyId), small: t('blocks.nameNotChecked') };
  return { main: b.partyNameMasked, small: customerLabel(b.partyId) };
}

/** While a block waits, someone with the checker role may lift their own request (D-151). Once a block is approved, neither the person who asked for it nor the customer themselves lifts it: a second person does, as with every decision here. The API checks again. */
export function whyNotLift(b: PaymentBlock, me: { subject: string; linkedCustomers: readonly string[] }): 'asker' | 'ownAccount' | null {
  if (b.status === 'APPROVED' && b.createdBy === me.subject) return 'asker';
  if (b.partyId && me.linkedCustomers.includes(b.partyId)) return 'ownAccount';
  return null;
}

/** What the block stops: the type under the name its orders are sent under, or every type. */
export function stoppedWord(b: PaymentBlock): string {
  return blockedType(b) ?? t('blocks.allTypes');
}

/** The payment types a block can be asked for, as the payments API lists them, by their wording. */
export function blockTypeOptions(codes: readonly string[]): { code: string; label: string }[] {
  return codes.map((code) => ({ code, label: word('paymentType', code) })).sort((a, b) => a.label.localeCompare(b.label));
}

export type Lookup =
  | { state: 'idle' }
  | { state: 'found'; name: string }
  | { state: 'unknown' }
  | { state: 'down' }
  | { state: 'failed'; error: unknown };

/** How a number lookup ended. A 404 or a 422 on the number is "no such customer"; a 503 still lets the block start. */
export function lookupOutcome(data: { nameMasked: string } | undefined, error: unknown): Lookup {
  if (data) return { state: 'found', name: data.nameMasked };
  if (!error) return { state: 'idle' };
  if (error instanceof ApiError) {
    if (error.status === 404 || error.status === 422) return { state: 'unknown' };
    if (error.status === 503 && error.code === 'CUSTOMER_UNAVAILABLE') return { state: 'down' };
  }
  return { state: 'failed', error };
}

/** The block can start with a reason and a name found, or a lookup that was down; any other failure stops it. */
export function canBlock(lookup: Lookup, reason: string): boolean {
  return reason.trim() !== '' && (lookup.state === 'found' || lookup.state === 'down');
}

/** What a block read again says about the change another person made. */
export function changedNote(block: PaymentBlock, now: Date, me: { subject: string; linkedCustomers: readonly string[] }): string | null {
  if (block.status === 'LIFTED') return t('blocks.changedLifted', { name: block.liftedByName ?? t('blocks.aColleague') });
  if (block.status === 'LAPSED' || (block.status === 'PENDING_APPROVAL' && new Date(block.expiresAt) <= now)) return t('blocks.changedLapsed');
  if (block.status === 'APPROVED') {
    const name = block.approvedByName ?? t('blocks.aColleague');
    const why = whyNotLift(block, me);
    if (!why) return t('blocks.changedApproved', { name });
    return `${t('blocks.changedApprovedNotYou', { name })} ${t(why === 'ownAccount' ? 'blocks.ownAccountShort' : 'blocks.askerCannotLift')}`;
  }
  return null;
}
