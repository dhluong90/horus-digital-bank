package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.domain.model.SubprocessResult;

/** Application steps supporting {@code pay-posting-v1}. */
public interface PostingSteps {

    SubprocessResult post(String tenantId, String key, String paymentType,
                          String holdId, String postingScheme, String creditorAccountId);
}
