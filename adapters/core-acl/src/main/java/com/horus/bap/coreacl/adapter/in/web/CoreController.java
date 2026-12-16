package com.horus.bap.coreacl.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreUseCase;
import com.horus.bap.coreacl.application.port.in.CoreUseCase.HoldAnswer;
import com.horus.bap.coreacl.application.service.CoreService;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreEntry;
import com.horus.bap.coreacl.domain.model.EntryPage;
import com.horus.bap.coreacl.domain.model.CoreBiller;
import com.horus.bap.coreacl.domain.model.CoreBillerFigures;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.application.port.in.CoreUseCase.LienAnswer;
import com.horus.bap.coreacl.domain.model.Lien;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.horus.bap.coreacl.domain.model.PlaceLien;
import com.horus.bap.coreacl.domain.model.ReleaseRestriction;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /core/v1}, called by {@code payments} only (D-080). The tenant comes from the token (AP-17). */
@RestController
class CoreController {

    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    private final CoreUseCase core;
    private final Clock clock;

    CoreController(CoreUseCase core, Clock clock) {
        this.clock = clock;
        this.core = core;
    }

    record MoneyDto(String currency, Long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record CoreAccountDto(String accountId, String customerId, String productCode, String currency, String status,
                          List<String> restrictions, MoneyDto balance, MoneyDto availableBalance, LocalDate businessDate,
                          String holderName, List<CoreLienDto> liens) {
        static CoreAccountDto of(CoreAccount a) {
            return new CoreAccountDto(a.accountId(), a.customerId(), a.productCode(), a.currency(), a.status(), a.restrictions(),
                    MoneyDto.of(a.balance()),
                    MoneyDto.of(a.availableBalance()), a.businessDate(), a.holderName(),
                    a.liens().stream().map(CoreLienDto::of).toList());
        }
    }

    record CoreHoldRequestDto(String accountId, MoneyDto amount, String reference, String purpose, Instant expiresAt) {
    }

    record CoreHoldDto(String holdId, String accountId, MoneyDto amount, String reference, String requestKey, String status,
                       Instant placedAt, Instant expiresAt, Instant releasedAt) {
        static CoreHoldDto of(Hold h) {
            return new CoreHoldDto(h.holdId(), h.accountId(), MoneyDto.of(h.amount()), h.reference(), h.requestKey(),
                    h.status().name(), h.placedAt(), h.expiresAt(), h.releasedAt());
        }
    }

    record CoreLienRequestDto(String accountId, MoneyDto amount, String reference, String reason, String releaseRestriction,
                              Instant expiresAt) {
    }

    record CoreLienReleaseDto(String satisfiedRestriction) {
    }

    record CoreLienDto(String lienId, String accountId, MoneyDto amount, String reference, String reason,
                       String releaseRestriction, String requestKey, String status, Instant placedAt, Instant expiresAt,
                       Instant releasedAt) {
        static CoreLienDto of(Lien l) {
            return new CoreLienDto(l.lienId(), l.accountId(), MoneyDto.of(l.amount()), l.reference(), l.reason(),
                    l.releaseRestriction().name(), l.requestKey(), l.status().name(), l.placedAt(), l.expiresAt(), l.releasedAt());
        }
    }

    record CoreLienListDto(List<CoreLienDto> data) {
    }

    record CoreBillerDto(String billerCode, String billerName, String kind, String settlementAccountId, String settlementBankCode,
                         String referenceRegex, String referenceCheck) {
        static CoreBillerDto of(CoreBiller b) {
            return new CoreBillerDto(b.billerCode(), b.billerName(), b.kind(), b.settlementAccountId(), b.settlementBankCode(),
                    b.referenceRegex(), b.referenceCheck());
        }
    }

    record CoreBillerListDto(List<CoreBillerDto> data) {
    }

    record CoreBillerFiguresRequestDto(String reference) {
        /** The reference is a card number or a loan reference: never printed. */
        @Override
        public String toString() {
            return "CoreBillerFiguresRequestDto[reference=****]";
        }
    }

    record CoreBillerFiguresDto(String billerCode, String kind, String customerId, MoneyDto statementBalance, MoneyDto minimumDue,
                                MoneyDto instalment, LocalDate dueDate) {
        static CoreBillerFiguresDto of(CoreBillerFigures f) {
            return new CoreBillerFiguresDto(f.billerCode(), f.kind(), f.customerId(), MoneyDto.of(f.statementBalance()),
                    MoneyDto.of(f.minimumDue()), MoneyDto.of(f.instalment()), f.dueDate());
        }
    }

    record CoreHoldListDto(List<CoreHoldDto> data) {
    }

    @GetMapping("/core/v1/accounts/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreAccountDto account(@PathVariable String accountId) {
        return CoreAccountDto.of(core.account(Caller.current().tenantId(), accountId));
    }

    record CoreEntryDto(String entryId, String accountId, String direction, MoneyDto amount, String entryType, LocalDate bookingDate,
                        LocalDate valueDate, Instant postedAt, String reference, String endToEndId, String holdId,
                        String counterpartyNameMasked, String payerNote, String description, MoneyDto balanceAfter) {
        static CoreEntryDto of(CoreEntry e) {
            return new CoreEntryDto(e.entryId(), e.accountId(), e.direction(), MoneyDto.of(e.amount()), e.entryType(), e.bookingDate(),
                    e.valueDate(), e.postedAt(), e.reference(), e.endToEndId(), e.holdId(), e.counterpartyNameMasked(), e.payerNote(),
                    e.description(), MoneyDto.of(e.balanceAfter()));
        }
    }

    record CoreEntryPageDto(List<CoreEntryDto> data, String nextCursor, boolean hasNext, LocalDate earliestAvailableDate) {
    }

    /** The account's entries (D-090). Personal data: never cached, never logged. */
    @GetMapping("/core/v1/accounts/{accountId}/entries")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    ResponseEntity<CoreEntryPageDto> entries(@PathVariable String accountId, @RequestParam(required = false) String customerId,
                                             @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                             @RequestParam(required = false) String reference, @RequestParam(required = false) String cursor,
                                             @RequestParam(defaultValue = "20") int limit) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (limit < 1 || limit > 100) {
            v.add(new ProblemBody.Violation("limit", "INVALID", "is 1 to 100"));
        }
        if (customerId != null && (customerId.isBlank() || customerId.length() > 64)) {
            v.add(new ProblemBody.Violation("customerId", "INVALID", "is 1 to 64 characters"));
        }
        if (reference != null && (reference.isBlank() || reference.length() > 64)) {
            v.add(new ProblemBody.Violation("reference", "INVALID", "is 1 to 64 characters"));
        }
        if (cursor != null && cursor.length() > 512) {
            v.add(new ProblemBody.Violation("cursor", "INVALID", "is at most 512 characters"));
        }
        if (from != null && to != null && (to.isBefore(from) || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 366)) {
            v.add(new ProblemBody.Violation("from", "INVALID", "from to to is a range of at most 366 days, from not after to"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
        }
        EntryPage page = core.entries(Caller.current().tenantId(), accountId, customerId, from, to, reference, cursor, limit);
        String next = page.hasNext() && !page.data().isEmpty()
                ? CoreService.cursorFor(accountId, from, to, reference, page.data().get(page.data().size() - 1)) : null;
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(new CoreEntryPageDto(page.data().stream().map(CoreEntryDto::of).toList(), next, page.hasNext(),
                        page.earliestAvailableDate()));
    }

    @GetMapping("/core/v1/billers")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreBillerListDto billers() {
        return new CoreBillerListDto(core.billers(Caller.current().tenantId()).stream().map(CoreBillerDto::of).toList());
    }

    @PostMapping("/core/v1/billers/{billerCode}:read-figures")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreBillerFiguresDto billerFigures(@PathVariable String billerCode, @RequestBody CoreBillerFiguresRequestDto body) {
        if (body == null || body.reference() == null || body.reference().isBlank() || body.reference().length() > 35
                || billerCode.isBlank() || billerCode.length() > 35) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed",
                    "reference is 1 to 35 characters and billerCode is 1 to 35 characters.");
        }
        return CoreBillerFiguresDto.of(core.billerFigures(Caller.current().tenantId(), billerCode, body.reference()));
    }

    @PostMapping("/core/v1/holds")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreHoldDto> place(@RequestHeader("Idempotency-Key") String key, @RequestBody CoreHoldRequestDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.accountId() == null || body.accountId().isBlank() || body.accountId().length() > 34) {
            v.add(new ProblemBody.Violation("accountId", "INVALID", "is required, at most 34 characters"));
        }
        if (body == null || body.amount() == null || body.amount().currency() == null || !CURRENCY.matcher(body.amount().currency()).matches()
                || body.amount().amountMinor() == null || body.amount().amountMinor() < 0) {
            v.add(new ProblemBody.Violation("amount", "INVALID", "currency is ISO 4217 and amountMinor is not negative"));
        }
        if (body == null || body.reference() == null || body.reference().isBlank() || body.reference().length() > 64) {
            v.add(new ProblemBody.Violation("reference", "INVALID", "is required, at most 64 characters"));
        }
        if (body != null && body.purpose() != null && !"PAYMENT".equals(body.purpose())) {
            v.add(new ProblemBody.Violation("purpose", "INVALID", "must be PAYMENT"));
        }
        if (key.length() > 128) {
            v.add(new ProblemBody.Violation("Idempotency-Key", "INVALID", "at most 128 characters"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
        }
        PlaceHold request = new PlaceHold(body.accountId(), Money.ofMinor(body.amount().currency(), body.amount().amountMinor()),
                body.reference(), "PAYMENT", body.expiresAt());
        HoldAnswer answer = core.place(Caller.current().tenantId(), key, request);
        return ResponseEntity.status(answer.status())
                .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                .body(CoreHoldDto.of(answer.hold()));
    }

    @GetMapping("/core/v1/holds")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreHoldListDto find(@RequestParam String reference, @RequestParam(defaultValue = "20") int limit) {
        if (reference.isBlank() || reference.length() > 64 || limit < 1 || limit > 20) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "reference is 1 to 64 characters; limit is 1 to 20.");
        }
        return new CoreHoldListDto(core.findHolds(Caller.current().tenantId(), reference, limit).stream().map(CoreHoldDto::of).toList());
    }

    @PostMapping("/core/v1/holds/{holdId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreHoldDto> release(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key) {
        HoldAnswer answer = core.release(Caller.current().tenantId(), key, holdId);
        return ResponseEntity.ok().header("Idempotency-Replayed", String.valueOf(answer.replayed())).body(CoreHoldDto.of(answer.hold()));
    }

    private static final Pattern REASON = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    @PostMapping("/core/v1/liens")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreLienDto> placeLien(@RequestHeader("Idempotency-Key") String key, @RequestBody CoreLienRequestDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.accountId() == null || body.accountId().isBlank() || body.accountId().length() > 34) {
            v.add(new ProblemBody.Violation("accountId", "INVALID", "is required, at most 34 characters"));
        }
        if (body == null || body.amount() == null || body.amount().currency() == null || !CURRENCY.matcher(body.amount().currency()).matches()
                || body.amount().amountMinor() == null || body.amount().amountMinor() <= 0) {
            v.add(new ProblemBody.Violation("amount", "INVALID", "currency is ISO 4217 and amountMinor is greater than zero"));
        }
        if (body == null || body.reference() == null || body.reference().isBlank() || body.reference().length() > 64) {
            v.add(new ProblemBody.Violation("reference", "INVALID", "is required, at most 64 characters"));
        }
        if (body == null || body.reason() == null || !REASON.matcher(body.reason()).matches()) {
            v.add(new ProblemBody.Violation("reason", "INVALID", "is required, upper case code of at most 32 characters"));
        }
        ReleaseRestriction restriction = null;
        try {
            restriction = body == null || body.releaseRestriction() == null ? null : ReleaseRestriction.valueOf(body.releaseRestriction());
        } catch (IllegalArgumentException e) {
            // reported below
        }
        if (restriction == null) {
            v.add(new ProblemBody.Violation("releaseRestriction", "INVALID", "must be STEP_UP, BRANCH or CORE_OPERATOR"));
        }
        if (body != null && body.expiresAt() != null && !body.expiresAt().isAfter(clock.instant())) {
            v.add(new ProblemBody.Violation("expiresAt", "INVALID", "must be in the future"));
        }
        if (key.length() > 128) {
            v.add(new ProblemBody.Violation("Idempotency-Key", "INVALID", "at most 128 characters"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
        }
        PlaceLien request = new PlaceLien(body.accountId(), Money.ofMinor(body.amount().currency(), body.amount().amountMinor()),
                body.reference(), body.reason(), restriction, body.expiresAt());
        LienAnswer answer = core.placeLien(Caller.current().tenantId(), Caller.current().subject(), key, request);
        return ResponseEntity.status(answer.status())
                .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                .body(CoreLienDto.of(answer.lien()));
    }

    @GetMapping("/core/v1/liens")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreLienListDto findLiens(@RequestParam(required = false) String accountId, @RequestParam(required = false) String reference,
                              @RequestParam(defaultValue = "20") int limit) {
        if ((accountId == null && reference == null) || (accountId != null && (accountId.isBlank() || accountId.length() > 34))
                || (reference != null && (reference.isBlank() || reference.length() > 64)) || limit < 1 || limit > 50) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed",
                    "Give accountId or reference (or both); limit is 1 to 50.");
        }
        return new CoreLienListDto(core.findLiens(Caller.current().tenantId(), accountId, reference, limit).stream()
                .map(CoreLienDto::of).toList());
    }

    @PostMapping("/core/v1/liens/{lienId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreLienDto> releaseLien(@PathVariable String lienId, @RequestHeader("Idempotency-Key") String key,
                                            @RequestBody CoreLienReleaseDto body) {
        ReleaseRestriction satisfied;
        try {
            satisfied = ReleaseRestriction.valueOf(body.satisfiedRestriction());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ProblemException.validation("satisfiedRestriction", "must be STEP_UP, BRANCH or CORE_OPERATOR");
        }
        LienAnswer answer = core.releaseLien(Caller.current().tenantId(), Caller.current().subject(), key, lienId, satisfied);
        return ResponseEntity.ok().header("Idempotency-Replayed", String.valueOf(answer.replayed())).body(CoreLienDto.of(answer.lien()));
    }
}
