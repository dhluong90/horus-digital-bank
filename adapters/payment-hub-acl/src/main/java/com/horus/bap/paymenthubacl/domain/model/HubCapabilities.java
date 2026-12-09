package com.horus.bap.paymenthubacl.domain.model;

/**
 * What a hub backend can do (capability matrix, {@code libs/adapter-sdk/docs/acl-contracts.md}). The ACL compensates
 * for a missing capability; it never lets the caller branch on the vendor.
 *
 * @param statusPush        row 1: the hub pushes statuses; without it the ACL polls and emits the same events
 * @param nativeIdempotency row 2: the hub dedups on our key or end-to-end id
 * @param honoursValidUntil row 4: the hub refuses an order it first sees after {@code validUntil}; only then is a
 *                          {@code NOT_FOUND} after {@code validUntil} plus the grace final for a forwarded submission
 * @param consumesHold      row 6a: the hub consumes the channel hold named by {@code holdReference} when it debits;
 *                          without it {@code payments} releases the hold once the hub accepts the order
 */
public record HubCapabilities(boolean statusPush, boolean nativeIdempotency, boolean honoursValidUntil, boolean consumesHold) {
}
