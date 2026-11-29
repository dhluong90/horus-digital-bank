package com.horus.bap.iam.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.iam.application.port.in.DeviceQuery;
import com.horus.bap.iam.domain.model.DeviceBinding;
import java.time.Instant;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Device binding facts API consumed by anti-scam cooling-off evaluation (W17). */
@RestController
@RequestMapping("/api/v1")
class DeviceController {

    private final DeviceQuery devices;

    DeviceController(DeviceQuery devices) {
        this.devices = devices;
    }

    record DeviceFactsDto(String deviceId, String partyId, String deviceLabel, String status, Instant activatedAt) {
        static DeviceFactsDto of(DeviceBinding d) {
            return new DeviceFactsDto(d.deviceId(), d.partyId(), d.deviceLabel(), d.status(), d.activatedAt());
        }
    }

    @GetMapping("/parties/{partyId}/devices/{deviceId}/facts")
    @PreAuthorize("hasAuthority('SCOPE_svc:iam.read')")
    DeviceFactsDto facts(@PathVariable String partyId, @PathVariable String deviceId) {
        Caller caller = Caller.current();
        return DeviceFactsDto.of(devices.deviceFacts(caller.tenantId(), partyId, deviceId));
    }
}
