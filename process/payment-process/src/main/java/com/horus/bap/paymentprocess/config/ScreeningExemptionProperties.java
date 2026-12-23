package com.horus.bap.paymentprocess.config;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * When a credit to the payer's own account needs no name screening (D-110). Account data does not yet say whether an account is a
 * trust, nominee, custodial, escrow or power-of-attorney account, so the exemption is an allow-list of the plain personal products:
 * any other product is screened as normal.
 *
 * @param ownAccountProducts product codes of both accounts that may be exempt; empty turns the exemption off.
 *                           This list decides the exemption (the decision is payment-process's and fails closed); payments only writes
 *                           its own copy to the audit row, from {@code payments.screening-exemption.own-account-products}.
 *                           The two services deploy independently and payments has no API that returns this list, so each keeps its own
 *                           copy; keep them equal
 * @param paymentTypes       payment types whose credit goes only to the creditor account, so they may be exempt; any other type is screened
 */
@Validated
@ConfigurationProperties("payment-process.screening")
public record ScreeningExemptionProperties(@DefaultValue({"EVERYDAY", "SAVINGS"}) Set<String> ownAccountProducts,
                                          @DefaultValue({"OWN_TRANSFER", "INTERNAL_TRANSFER"}) Set<String> paymentTypes) {
}
