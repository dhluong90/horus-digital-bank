package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
import java.util.List;

/** Bank caps per payment type, changed by maker-checker (#299). */
public interface BankLimitUseCase {

    record Propose(String tenantId, String limitType, String channel, Money dailyLimit, Money perPaymentLimit,
                   String reason, String actor, String correlationId) {}

    record Approve(String tenantId, String changeId, long expectedVersion, String actor, String correlationId) {}

    record Reject(String tenantId, String changeId, long expectedVersion, String reason, String actor, String correlationId) {}

    BankLimitChange propose(Propose command);

    BankLimitChange approve(Approve command);

    BankLimitChange reject(Reject command);

    BankLimitChange get(String tenantId, String changeId);

    List<BankLimitChange> list(String tenantId, BankLimitChangeStatus status);

    List<BankLimitCap> caps(String tenantId);
}
