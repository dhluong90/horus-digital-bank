package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What the bank profile and the calendar decide for scheduled orders (D-089, D-111).
 *
 * @param modes         payment type to NONE, ONE_OFF or RECURRING; a type not listed is NONE
 * @param calendar      the working days a date rolls to
 * @param maxDaysAhead  how far ahead an order may be dated
 * @param catchUpDays   how many days late an announced payment of a plan is still made
 * @param instructions  where standing instructions live
 * @param instructionIds makes the id of a new standing instruction
 */
public record Scheduling(Map<String, String> modes, BusinessCalendar calendar, int maxDaysAhead, int catchUpDays,
                         StandingInstructionStore instructions, Supplier<String> instructionIds) {

    /** No scheduling at all: a dated order is refused. For tests and services that do not schedule. */
    public static final Scheduling OFF = new Scheduling(Map.of(), BusinessCalendar.everyDay(), 0, 0, null, () -> {
        throw new IllegalStateException("scheduling is off");
    });

    public Scheduling {
        modes = Map.copyOf(modes);
    }

    public String modeOf(String paymentType) {
        return modes.getOrDefault(paymentType, "NONE");
    }

    AnnouncedPayments announced() {
        return new AnnouncedPayments(instructions, calendar, catchUpDays);
    }

    public boolean on() {
        return instructions != null;
    }
}
