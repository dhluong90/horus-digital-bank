package com.horus.bap.customer.application.service;

/** What the contact read needs from configuration (see ContactProperties): the bank's name and how much of the number stays visible. */
public record ContactSettings(String bankName, int visiblePrefix, int visibleSuffix) {
}
