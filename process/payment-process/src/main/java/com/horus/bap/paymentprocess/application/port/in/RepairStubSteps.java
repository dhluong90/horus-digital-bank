package com.horus.bap.paymentprocess.application.port.in;

import java.util.Map;

/** Local handler contract for default gateway flows routed to the manual repair stub. */
public interface RepairStubSteps {

    Map<String, Object> parkForRepair(String tenantId, String paymentId, String stage);
}
