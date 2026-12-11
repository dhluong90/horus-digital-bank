package com.horus.bap.payments.application.service;

import java.util.Set;

/**
 * When an own-bank account may be paid, so the bank may show its holder's name (#370).
 *
 * @param payableStatuses     core statuses that can receive a payment, for example ACTIVE
 * @param blockingRestrictions core restrictions that stop credits, for example CREDIT_BLOCKED
 */
public record OwnBankNamePolicy(Set<String> payableStatuses, Set<String> blockingRestrictions) {

    public OwnBankNamePolicy {
        payableStatuses = Set.copyOf(payableStatuses);
        blockingRestrictions = Set.copyOf(blockingRestrictions);
    }

    public boolean payable(String status, java.util.Collection<String> restrictions) {
        return status != null && payableStatuses.contains(status) && restrictions.stream().noneMatch(blockingRestrictions::contains);
    }
}
