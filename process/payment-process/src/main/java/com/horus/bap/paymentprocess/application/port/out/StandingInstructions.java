package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

/** A repeating payment as {@code payments} keeps it (#312). The process reads it on the day an occurrence is due. */
public interface StandingInstructions {

    /**
     * The payment of the plan that was asked for, with the plan's own date for it. An order for a later payment must name that date.
     * {@code payable} is false once it is past the catch-up window of payments or was reported as missed.
     */
    record LastDue(int occurrence, LocalDate executionDate, boolean payable, Boolean approvalMissing) {
        public LastDue(int occurrence, LocalDate executionDate, boolean payable) {
            this(occurrence, executionDate, payable, false);
        }

    }

    /**
     * What an occurrence needs. {@code creditor} is the creditor object as payments holds it ({@code kind} ACCOUNT or BILLER; a
     * proxy is never repeated, because its name check expires). It holds personal data and is never logged.
     */
    record Instruction(String instructionId, String partyId, String paymentType, String status, String debtorAccountId, Money amount,
                       Map<String, Object> creditor, String remittance, LastDue lastDue) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }

        /** An announced occurrence can still be paid while the plan runs, and after the last one was announced (COMPLETED); never after a stop. */
        public boolean runnable() {
            return "ACTIVE".equals(status) || "COMPLETED".equals(status);
        }

        @Override
        public String toString() {
            return "Instruction[instructionId=" + instructionId + ", paymentType=" + paymentType + ", status=" + status + "]";
        }
    }

    /** The plan, with {@code lastDue} for payment {@code occurrence} of it; that is absent when payments never announced this payment. */
    Optional<Instruction> find(String tenantId, String instructionId, String partyId, int occurrence);

    /** The bill reference in clear for one occurrence of a bill plan; empty once the plan stopped or when it has none. Never logged. */
    Optional<String> billReference(String tenantId, String instructionId, String partyId);

    /** Tells payments that an announced occurrence will not be paid, so the customer is told. {@code reason} is a code. Safe to repeat. */
    void reportMissed(String tenantId, String instructionId, String partyId, int occurrence, String reason);
}
