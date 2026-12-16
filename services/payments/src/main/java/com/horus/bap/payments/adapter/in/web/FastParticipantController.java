package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.payments.adapter.in.web.Dtos.FastParticipantDto;
import com.horus.bap.payments.adapter.in.web.Dtos.FastParticipantListDto;
import com.horus.bap.payments.application.port.in.FastParticipantUseCase;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Singapore FAST participant bank codes and account number formats (W13). */
@RestController
@RequestMapping("/api/v1/fast-participants")
class FastParticipantController {

    private final FastParticipantUseCase participants;

    FastParticipantController(FastParticipantUseCase participants) {
        this.participants = participants;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')")
    FastParticipantListDto list(@RequestParam(required = false) Boolean active) {
        return new FastParticipantListDto(
            participants.list(active).stream().map(FastParticipantDto::of).toList()
        );
    }

    @GetMapping("/{bankCode}")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')")
    FastParticipantDto get(@PathVariable String bankCode) {
        return FastParticipantDto.of(participants.get(bankCode));
    }
}
