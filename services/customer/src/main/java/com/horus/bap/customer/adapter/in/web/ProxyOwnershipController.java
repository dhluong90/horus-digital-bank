package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customer.application.port.in.ProxyOwnershipUseCase;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** "Is this mobile or NRIC mine?" for PayNow registration (#295). The tenant comes from the token; the value is never logged. */
@RestController
@RequestMapping("/api/v1/parties/{partyId}/proxy-ownership-checks")
class ProxyOwnershipController {

    private final ProxyOwnershipUseCase ownership;

    ProxyOwnershipController(ProxyOwnershipUseCase ownership) {
        this.ownership = ownership;
    }

    record Request(String proxyType, String proxyValue) {
    }

    record Answer(boolean owned) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.read')")
    Answer check(@PathVariable String partyId, @RequestBody Request b) {
        if (b == null || b.proxyType() == null || !(b.proxyType().equals("MOBILE") || b.proxyType().equals("NRIC"))) {
            throw ProblemException.validation("proxyType", "must be MOBILE or NRIC");
        }
        if (b.proxyValue() == null || b.proxyValue().isBlank() || b.proxyValue().length() > 64) {
            throw ProblemException.validation("proxyValue", "must be 1 to 64 characters");
        }
        return new Answer(ownership.owns(Caller.current().tenantId(), partyId, b.proxyType(), b.proxyValue()));
    }
}
