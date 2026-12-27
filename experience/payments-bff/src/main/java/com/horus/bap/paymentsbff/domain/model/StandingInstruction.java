package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.LocalDate;

/**
 * A repeating payment as the customer sees it (#312). The payee is shown as a label, never as the full account number or the bill
 * reference: {@code payeeLabel} is the last four digits of an account, or the biller's code.
 *
 * @param payeeName        the payee's name as payments gives it, already masked for a person; null when none is stored
 * @param status           ACTIVE, STOPPED or COMPLETED; an open list, a client tolerates a value it does not know (D-107)
 * @param nextOccurrence   the number of the next payment that has not started
 * @param nextRun          the day it runs, after the calendar moved it; null once stopped or complete
 * @param count            how many payments in all, or null when the plan has no count
 * @param endDate          the day the plan ends, or null
 * @param cancelledOccurrence the payment that a skip or a stop just cancelled; null when it cancelled none, and on a list
 */
public record StandingInstruction(String instructionId, String status, String paymentType, String debtorAccountId, Money amount,
                                  String payeeLabel, String payeeName, String remittance, String frequency, int interval, Integer count, LocalDate endDate,
                                  int nextOccurrence, LocalDate nextRun, Integer cancelledOccurrence) {

    /** What identifies the payee without exposing it: {@code ••••6789} for an account, the code for a biller, nothing otherwise. */
    public static String labelOf(String kind, String accountNumber, String billerCode) {
        if ("BILLER".equals(kind)) {
            return billerCode;
        }
        if ("ACCOUNT".equals(kind) && accountNumber != null && !accountNumber.isBlank()) {
            String tail = accountNumber.length() <= 4 ? accountNumber : accountNumber.substring(accountNumber.length() - 4);
            return "••••" + tail;
        }
        return null;
    }
}
