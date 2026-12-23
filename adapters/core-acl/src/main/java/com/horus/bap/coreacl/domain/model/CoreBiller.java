package com.horus.bap.coreacl.domain.model;

/**
 * A biller whose settlement the card or loan processor owns: the bank's own card or loan. The destination is the processor's
 * collection account and never comes from the customer.
 *
 * @param kind           {@code OWN_CARD}, {@code OWN_LOAN} or a value a later processor adds
 * @param referenceCheck an extra check digit rule such as {@code LUHN}, or null
 */
public record CoreBiller(String billerCode, String billerName, String kind, String settlementAccountId, String settlementBankCode,
                         String referenceRegex, String referenceCheck) {
}
