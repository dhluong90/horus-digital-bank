package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.LookupDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.LookupRequest;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.OwnBankNameDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.ParticipantDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.ParticipantList;
import com.horus.bap.paymentsbff.application.port.in.LookupsUseCase;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Name checks and the bank list. The party is the token's customer; the body never names it. */
@RestController
@RequestMapping("/v1/payments")
class LookupsController {

    private final LookupsUseCase lookups;

    LookupsController(LookupsUseCase lookups) {
        this.lookups = lookups;
    }

    @PostMapping("/proxy-lookups")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LookupDto> create(@RequestHeader("Idempotency-Key") String key, @RequestBody LookupRequest b) {
        if (b == null || blank(b.method()) || blank(b.value()) == blank(b.qrPayload())) {
            throw ProblemException.validation("body", "send method and exactly one of value and qrPayload");
        }
        Caller caller = Caller.current();
        return ResponseEntity.ok(LookupDto.of(lookups.lookup(caller.tenantId(), caller.requireCustomer(), key, b.method(), b.value(), b.qrPayload())));
    }

    @PostMapping("/proxy-lookups/{lookupId}:confirm")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LookupDto> confirm(@RequestHeader("Idempotency-Key") String key, @PathVariable String lookupId) {
        Caller caller = Caller.current();
        return ResponseEntity.ok(LookupDto.of(lookups.confirm(caller.tenantId(), caller.requireCustomer(), key, lookupId)));
    }

    @GetMapping("/own-bank-accounts/{accountNumber}/holder-name")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<OwnBankNameDto> ownBankName(@PathVariable String accountNumber) {
        Caller caller = Caller.current();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(OwnBankNameDto.of(lookups.ownBankName(caller.tenantId(), caller.requireCustomer(), accountNumber)));
    }

    @GetMapping("/fast-participants")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<ParticipantList> participants(@RequestParam(required = false) Boolean active) {
        Caller caller = Caller.current();
        return ResponseEntity.ok(new ParticipantList(
                lookups.participants(caller.tenantId(), caller.requireCustomer(), active).stream().map(ParticipantDto::of).toList()));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
