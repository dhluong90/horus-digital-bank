package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.Map;
import java.util.Optional;

/** A repeating payment as {@code payments} keeps it (#312). The process reads it on the day an occurrence is due. */
public interface StandingInstructions {

    /**
     * What an occurrence needs. {@code creditor} is the creditor object as payments holds it ({@code kind} ACCOUNT or BILLER; a
     * proxy is never repeated, because its name check expires). It holds personal data and is never logged.
     */
    record Instruction(String instructionId, String partyId, String paymentType, String status, String debtorAccountId, Money amount,
                       Map<String, Object> creditor, String remittance) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        @Override
        public String toString() {
            return "Instruction[instructionId=" + instructionId + ", paymentType=" + paymentType + ", status=" + status + "]";
        }
    }

    Optional<Instruction> find(String tenantId, String instructionId, String partyId);
}
