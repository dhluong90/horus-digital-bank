package com.horus.bap.paymentsbff.domain.model;

import java.util.List;

/**
 * One way to pay the app can offer: the channel type it sends in {@code createPayment} and whether the tenant allows it now.
 *
 * @param type      the channel type, for example {@code PAYNOW_PROXY}
 * @param available false when the tenant's bank profile has the type off, an operator switched it off, or the profile does not know it
 * @param proxyMethods the kinds of PayNow proxy payments takes for its payment type; empty when payments names none (#682)
 */
public record PayMethod(String type, boolean available, List<String> proxyMethods) {
}
