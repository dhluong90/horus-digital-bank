package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.domain.model.SubprocessResult;

/** Application steps supporting the {@code pay-rail-onus-v1} rail subprocess. */
public interface RailOnUsSteps {

    SubprocessResult executeOnUs(String tenantId, String uetr, int occurrence,
                                 String creditorAccountId, String currency);
}
