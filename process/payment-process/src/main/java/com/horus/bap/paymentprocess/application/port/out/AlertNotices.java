package com.horus.bap.paymentprocess.application.port.out;

/** Remembers which alert events already told the customer, so an event delivered twice sends one alert. */
public interface AlertNotices {

    boolean told(String tenantId, String eventId);

    void markTold(String tenantId, String eventId, String alertId, String kind);
}
