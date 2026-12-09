package com.horus.bap.coreacl.domain.model;

/**
 * The capability matrix entries of a core backend (acl-contracts section 2).
 *
 * @param nativeIdempotency 2: the core deduplicates on our key, so a call may be resent with the same key
 * @param holdQuery         7: the core finds holds by our reference, so a timed-out place is resolved by query
 */
public record CoreCapabilities(boolean nativeIdempotency, boolean holdQuery) {
}
