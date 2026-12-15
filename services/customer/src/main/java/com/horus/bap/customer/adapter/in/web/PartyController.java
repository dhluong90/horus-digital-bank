package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customer.adapter.in.web.Dtos.AccountRelationshipDto;
import com.horus.bap.customer.adapter.in.web.Dtos.AccountRelationshipList;
import com.horus.bap.customer.adapter.in.web.Dtos.PartyPaymentFactsDto;
import com.horus.bap.customer.adapter.in.web.Dtos.PayeeDto;
import com.horus.bap.customer.adapter.in.web.Dtos.PayeeList;
import com.horus.bap.customer.application.port.in.PartyQuery;
import com.horus.bap.customer.application.service.NotFound;
import com.horus.bap.customer.domain.model.Payee;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Party facts read API consumed by payment eligibility and validation stages (W07). */
@RestController
@RequestMapping("/api/v1")
class PartyController {

    private final PartyQuery parties;

    PartyController(PartyQuery parties) {
        this.parties = parties;
    }

    @GetMapping("/parties/{partyId}/payment-facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    PartyPaymentFactsDto paymentFacts(@PathVariable String partyId) {
        Caller caller = Caller.current();
        return PartyPaymentFactsDto.of(parties.factsOf(caller.tenantId(), partyId));
    }

    @GetMapping("/parties/{partyId}/contact")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    Dtos.ContactDto contact(@PathVariable String partyId) {
        Caller caller = Caller.current();
        // Fail closed: a number is personal data, so the caller must act for this very party. Never read from a body or another party's id.
        if (!caller.requireCustomer().equals(partyId)) {
            throw new ProblemException(403, "CUSTOMER_MISMATCH", "Forbidden",
                    "partyId is not the customer the calling service acts for.");
        }
        return Dtos.ContactDto.of(parties.contactOf(caller.tenantId(), partyId));
    }

    @GetMapping("/parties/{partyId}/account-relationships/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    AccountRelationshipDto accountRelationship(@PathVariable String partyId, @PathVariable String accountId) {
        Caller caller = Caller.current();
        return AccountRelationshipDto.of(parties.relationshipOf(caller.tenantId(), partyId, accountId));
    }

    @GetMapping("/parties/{partyId}/account-relationships")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    AccountRelationshipList accountRelationships(@PathVariable String partyId) {
        Caller caller = Caller.current();
        // Fail closed: the caller must act for a customer (X-Customer-Id on an on-behalf service token), and only for this party.
        if (!caller.requireCustomer().equals(partyId)) {
            throw new ProblemException(403, "CUSTOMER_MISMATCH", "Forbidden",
                    "partyId is not the customer the calling service acts for.");
        }
        return new AccountRelationshipList(parties.relationshipsOf(caller.tenantId(), partyId).stream()
                .map(AccountRelationshipDto::of).toList());
    }

    @GetMapping("/parties/{partyId}/payees")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    PayeeList listPayees(@PathVariable String partyId) {
        Caller caller = Caller.current();
        return new PayeeList(parties.payeesOf(caller.tenantId(), partyId).stream().map(PayeeDto::of).toList());
    }

    @GetMapping("/payees/{payeeId}/facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    PayeeDto payeeFacts(@PathVariable String payeeId) {
        Caller caller = Caller.current();
        // Fail closed: the caller must act for a customer, and a payee that is not that customer's is the same 404 as a missing one.
        String customerId = caller.requireCustomer();
        Payee payee = parties.payeeFacts(caller.tenantId(), payeeId);
        if (!customerId.equals(payee.partyId())) {
            throw new NotFound("PAYEE_NOT_FOUND", "Payee " + payeeId + " not found");
        }
        return PayeeDto.of(payee);
    }
}
