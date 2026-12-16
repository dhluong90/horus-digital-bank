package com.horus.bap.coreacl.adapter.out.simulated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.LocalDate;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The {@code simulated} core backend (D-079). Used only when {@code acl.core.backend=simulated}. Every tenant starts with
 * the same seeded accounts; the control API changes one tenant's copy.
 *
 * @param controlEnabled    expose the control API under {@code /core/v1/simulator}; tests and demos only, never in a bank profile
 * @param nativeIdempotency default capability 2: the core deduplicates on our key (false is the "old core" mode)
 * @param businessDate      the core's business date; null follows the calendar date in the bank's time zone
 * @param zone              the bank's time zone
 * @param accounts          the seeded accounts, the same as the demo core's seed
 * @param earliestEntryDate the oldest booking date the entries read can return; null sets no limit
 * @param billers           the billers the simulated card and loan processor serves, with the references it knows (D-114)
 */
@Validated
@ConfigurationProperties("acl.core.simulated")
public record SimulatedCoreProperties(boolean controlEnabled, Boolean nativeIdempotency, LocalDate businessDate,
                                      java.time.ZoneId zone, @Valid List<Account> accounts, LocalDate earliestEntryDate,
                                      @Valid List<Biller> billers) {

    public SimulatedCoreProperties {
        nativeIdempotency = nativeIdempotency == null || nativeIdempotency;
        zone = zone == null ? java.time.ZoneId.of("Asia/Singapore") : zone;
        accounts = accounts == null ? List.of() : List.copyOf(accounts);
        billers = billers == null ? List.of() : List.copyOf(billers);
    }

    /**
     * @param id           core account id, for example 100-200001-1
     * @param customerId   the owner as the core knows it (CIF), for example C-1001; required, because payments takes
     *                     account ownership from it (#355) and a seeded account without an owner could never be paid from
     * @param productCode  the core product, for example EVERYDAY or SAVINGS
     * @param holderName   the name the core holds for the account holder, for example Satish Kumar; null when the core does not say
     * @param currency     ISO 4217 code
     * @param balanceMinor ledger balance in minor units
     * @param status       ACTIVE, DORMANT, RESTRICTED or CLOSED
     * @param restrictions DEBIT_BLOCKED, CREDIT_BLOCKED, DIGITAL_DEBIT_BLOCKED, LIEN_PRESENT
     */
    public record Account(@NotBlank String id, @NotBlank String customerId, String productCode, String holderName, @NotBlank String currency,
                          @NotNull @PositiveOrZero Long balanceMinor, String status, List<String> restrictions) {

        public Account {
            status = status == null ? "ACTIVE" : status;
            restrictions = restrictions == null ? List.of() : List.copyOf(restrictions);
        }
    }

    /**
     * A biller of the simulated processor.
     *
     * @param code                the biller code, for example OWN-CARD
     * @param kind                OWN_CARD or OWN_LOAN
     * @param settlementAccountId the processor's collection account
     * @param settlementBankCode  the bank that holds it
     * @param referenceRegex      the format of a reference
     * @param referenceCheck      LUHN, or null for none
     * @param references          the references the processor knows and what it returns for each
     */
    public record Biller(@NotBlank String code, @NotBlank String name, @NotBlank String kind, @NotBlank String settlementAccountId,
                         @NotBlank String settlementBankCode, @NotBlank String referenceRegex, String referenceCheck,
                         @Valid List<Reference> references) {

        public Biller {
            references = references == null ? List.of() : List.copyOf(references);
        }
    }

    /**
     * One card or loan the simulated processor knows. A null figure is one the processor does not return, so the channel shows
     * no row for it: a loan has no statement balance and no minimum due.
     */
    public record Reference(@NotBlank String reference, @NotBlank String customerId, String currency, @PositiveOrZero Long statementBalanceMinor,
                            @PositiveOrZero Long minimumDueMinor, @PositiveOrZero Long instalmentMinor, LocalDate dueDate) {

        public Reference {
            currency = currency == null ? "SGD" : currency;
        }
    }
}
