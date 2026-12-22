package com.horus.bap.paymenthubacl.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.FxQuoteDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.FxQuoteRequestDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.HubAvailabilityDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.HubOrderReportPageDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.HubProblemDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.MandateCustomerDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.MandateDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.MandateLimitDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.MandateListDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.PaymentInstructionDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.PaymentOrderStatusDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ProxyLookupDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ProxyLookupRequestDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ProxyRegistrationDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ProxyRegistrationListDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ProxyRegistrationRequestDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.RecallDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.RecallRequestDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.ServiceLevelAvailabilityDto;
import com.horus.bap.paymenthubacl.adapter.in.web.HubDtos.SubmitAckDto;
import com.horus.bap.paymenthubacl.application.port.in.OrderReportUseCase;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.MandateAnswer;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.RecallAnswerView;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.RegistrationAnswer;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.RemovalAnswer;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.SubmitAnswer;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequest;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.application.service.OrderReportService.SnapshotLimit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /hub/v1}, called by {@code payments} only (ADR-0008). The tenant comes from the token (AP-17). */
@RestController
class HubController {

    private static final Set<String> RECALL_REASONS = Set.of("DUPL", "FRAD", "TECH", "CUST", "AC03", "AM09");

    private final PaymentHubUseCase hub;
    private final OrderReportUseCase reports;
    private final Clock clock;

    HubController(PaymentHubUseCase hub, OrderReportUseCase reports, Clock clock) {
        this.hub = hub;
        this.reports = reports;
        this.clock = clock;
    }

    @PostMapping("/hub/v1/payment-orders")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<?> submit(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentInstructionDto body,
                             HttpServletRequest request) {
        if (body == null) {
            throw HubDtos.badRequest(List.of(new ProblemBody.Violation("body", "REQUIRED", "is required")));
        }
        SubmitAnswer answer = hub.submit(Caller.current().tenantId(), key, body.toDomain(), Correlation.current());
        if (answer.status() == 202) {
            return ResponseEntity.accepted()
                    .header("Location", "/hub/v1/payment-orders/" + answer.ack().endToEndId())
                    .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(SubmitAckDto.of(answer.ack()));
        }
        return problem(HubProblemDto.of(answer.refusal(), request.getRequestURI()));
    }

    @GetMapping("/hub/v1/payment-orders/{endToEndId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    PaymentOrderStatusDto status(@PathVariable String endToEndId) {
        return PaymentOrderStatusDto.of(hub.status(Caller.current().tenantId(), endToEndId));
    }

    @PostMapping("/hub/v1/payment-orders/{endToEndId}:recall")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<?> recall(@PathVariable String endToEndId, @RequestHeader("Idempotency-Key") String key,
                             @RequestBody RecallRequestDto body, HttpServletRequest request) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.reason() == null || !RECALL_REASONS.contains(body.reason())) {
            v.add(new ProblemBody.Violation("reason", "INVALID", "must be DUPL, FRAD, TECH, CUST, AC03 or AM09"));
        }
        if (body == null || body.caseReference() == null || body.caseReference().isBlank() || body.caseReference().length() > 35) {
            v.add(new ProblemBody.Violation("caseReference", "INVALID", "is required, at most 35 characters"));
        }
        if (!v.isEmpty()) {
            throw HubDtos.badRequest(v);
        }
        RecallAnswerView answer = hub.requestRecall(Caller.current().tenantId(), key, endToEndId,
                new RecallRequest(body.reason(), body.caseReference(), body.customerDeclarationAt(), body.additionalInformation()));
        if (answer.status() == 202) {
            return ResponseEntity.accepted()
                    .header("Location", "/hub/v1/payment-orders/" + endToEndId + "/recalls/" + answer.recall().recallId())
                    .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(RecallDto.of(answer.recall()));
        }
        return problem(HubProblemDto.of(answer.refusal(), request.getRequestURI()));
    }

    @GetMapping("/hub/v1/payment-orders/{endToEndId}/recalls/{recallId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    RecallDto readRecall(@PathVariable String endToEndId, @PathVariable String recallId) {
        return RecallDto.of(hub.recall(Caller.current().tenantId(), endToEndId, recallId));
    }

    @PostMapping("/hub/v1/proxy-lookups")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    ProxyLookupDto lookup(@RequestBody ProxyLookupRequestDto body) {
        if (body == null || body.proxyType() == null || body.proxyValue() == null || body.proxyValue().isBlank()
                || !Set.of("MOBILE", "NRIC", "UEN", "VPA", "FOREIGN_MOBILE").contains(body.proxyType())) {
            throw HubDtos.badRequest(List.of(new ProblemBody.Violation("proxyType", "INVALID", "proxyType and proxyValue are required")));
        }
        return ProxyLookupDto.of(hub.lookupProxy(Caller.current().tenantId(),
                new ProxyQuery(body.proxyType(), body.proxyValue(), body.destinationCountry())));
    }

    @PostMapping("/hub/v1/proxy-registrations")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<?> registerProxy(@RequestHeader("Idempotency-Key") String key, @RequestBody ProxyRegistrationRequestDto body,
                                    HttpServletRequest request) {
        if (body == null) {
            throw HubDtos.badRequest(List.of(new ProblemBody.Violation("body", "REQUIRED", "is required")));
        }
        RegistrationAnswer answer = hub.registerProxy(Caller.current().tenantId(), key, body.toDomain());
        if (answer.status() == 201) {
            return ResponseEntity.status(201)
                    .header("Location", "/hub/v1/proxy-registrations/" + answer.registration().registrationId())
                    .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ProxyRegistrationDto.of(answer.registration()));
        }
        return problem(HubProblemDto.of(answer.refusal(), request.getRequestURI()));
    }

    @GetMapping("/hub/v1/proxy-registrations")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    ProxyRegistrationListDto proxyRegistrations(@RequestParam(required = false) String customerId) {
        return new ProxyRegistrationListDto(hub.proxyRegistrations(Caller.current().tenantId(), HubDtos.customerId(customerId))
                .stream().map(ProxyRegistrationDto::of).toList());
    }

    @DeleteMapping("/hub/v1/proxy-registrations/{registrationId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<?> removeProxy(@PathVariable String registrationId, @RequestParam(required = false) String customerId,
                                  @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) {
        RemovalAnswer answer = hub.removeProxy(Caller.current().tenantId(), key, registrationId, HubDtos.customerId(customerId));
        if (answer.status() == 204) {
            return ResponseEntity.noContent().header("Idempotency-Replayed", String.valueOf(answer.replayed())).build();
        }
        return problem(HubProblemDto.of(answer.refusal(), request.getRequestURI()));
    }

    @GetMapping("/hub/v1/mandates")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    MandateListDto mandates(@RequestParam(required = false) String customerId, @RequestParam(required = false) String status) {
        return new MandateListDto(hub.mandates(Caller.current().tenantId(), HubDtos.customerId(customerId), HubDtos.parseMandateStatus(status))
                .stream().map(MandateDto::of).toList());
    }

    @GetMapping("/hub/v1/mandates/{mandateId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    MandateDto mandate(@PathVariable String mandateId, @RequestParam(required = false) String customerId) {
        return MandateDto.of(hub.mandate(Caller.current().tenantId(), HubDtos.customerId(customerId), mandateId));
    }

    @PostMapping("/hub/v1/mandates/{mandateId}:approve")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<MandateDto> approveMandate(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                              @RequestBody MandateLimitDto body) {
        requireBody(body);
        return mandateAnswer(hub.approveMandate(Caller.current().tenantId(), key, mandateId, body.customerId(), body.limit()));
    }

    @PostMapping("/hub/v1/mandates/{mandateId}:set-limit")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<MandateDto> setMandateLimit(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                               @RequestBody MandateLimitDto body) {
        requireBody(body);
        return mandateAnswer(hub.setMandateLimit(Caller.current().tenantId(), key, mandateId, body.customerId(), body.limit(), body.proved()));
    }

    @PostMapping("/hub/v1/mandates:apply-account-state")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.account-state')")
    ResponseEntity<HubDtos.AccountStateResultDto> applyAccountState(@RequestHeader("Idempotency-Key") String key,
                                                                    @RequestBody HubDtos.AccountStateDto body) {
        requireBody(body);
        body.validate();
        PaymentHubUseCase.AccountStateAnswer a = hub.applyAccountState(Caller.current().tenantId(), key, body.accountId(),
                body.accountState(), body.stateVersion());
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (a.replayed()) {
            ok.header("Idempotency-Replayed", "true");
        }
        return ok.contentType(MediaType.APPLICATION_JSON).body(new HubDtos.AccountStateResultDto(a.mandateIds().size(), a.mandateIds()));
    }

    @PostMapping("/hub/v1/mandates/{mandateId}:reject")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<MandateDto> rejectMandate(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody MandateCustomerDto body) {
        requireBody(body);
        return mandateAnswer(hub.rejectMandate(Caller.current().tenantId(), key, mandateId, body.customer()));
    }

    @PostMapping("/hub/v1/mandates/{mandateId}:cancel")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.write')")
    ResponseEntity<MandateDto> cancelMandate(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody MandateCustomerDto body) {
        requireBody(body);
        return mandateAnswer(hub.cancelMandate(Caller.current().tenantId(), key, mandateId, body.customer()));
    }

    private static void requireBody(Object body) {
        if (body == null) {
            throw HubDtos.badRequest(List.of(new ProblemBody.Violation("body", "REQUIRED", "is required")));
        }
    }

    private static ResponseEntity<MandateDto> mandateAnswer(MandateAnswer answer) {
        return ResponseEntity.ok().header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                .contentType(MediaType.APPLICATION_JSON).body(MandateDto.of(answer.mandate()));
    }

    /** A read sent as POST so the amount stays out of the URL; it takes no idempotency key and each call is a new quote (#352). */
    @PostMapping("/hub/v1/fx-quotes")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    ResponseEntity<FxQuoteDto> fxQuote(@RequestBody FxQuoteRequestDto body) {
        if (body == null) {
            throw HubDtos.badRequest(List.of(new ProblemBody.Violation("body", "REQUIRED", "is required")));
        }
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(FxQuoteDto.of(hub.requestFxQuote(Caller.current().tenantId(), body.toDomain())));
    }

    /** The hub's daily order report, one snapshot read in pages (#351). A financial, not a personal, data class: `no-store`. */
    @GetMapping("/hub/v1/order-reports")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    ResponseEntity<HubOrderReportPageDto> orderReport(@RequestParam(required = false) String businessDate,
                                                      @RequestParam(required = false) String serviceLevel,
                                                      @RequestParam(required = false) String cursor,
                                                      @RequestParam(required = false) String limit, HttpServletResponse response) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        LocalDate date = null;
        try {
            date = businessDate == null ? null : LocalDate.parse(businessDate);
        } catch (DateTimeParseException e) {
            // reported below
        }
        if (date == null) {
            v.add(new ProblemBody.Violation("businessDate", "INVALID", "is required, as a date such as 2026-12-16"));
        }
        ServiceLevel level = serviceLevel == null ? null : HubDtos.parseLevel(v, serviceLevel);
        int size = 100;
        if (limit != null) {
            try {
                size = Integer.parseInt(limit);
            } catch (NumberFormatException e) {
                size = 0;
            }
            if (size < 1 || size > 500) {
                v.add(new ProblemBody.Violation("limit", "INVALID", "must be 1 to 500"));
            }
        }
        if (cursor != null && cursor.length() > 512) {
            v.add(new ProblemBody.Violation("cursor", "INVALID", "is too long"));
        }
        if (!v.isEmpty()) {
            throw HubDtos.badRequest(v);
        }
        Caller caller = Caller.current();
        try {
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(HubOrderReportPageDto.of(
                    reports.page(caller.tenantId(), String.valueOf(caller.subject()), date, level, cursor, size)));
        } catch (SnapshotLimit e) {
            response.setHeader("Retry-After", String.valueOf(e.retryAfterSeconds()));
            throw e;
        }
    }

    @GetMapping("/hub/v1/availability")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.read')")
    HubAvailabilityDto availability(@RequestParam(required = false) String serviceLevel) {
        ServiceLevel only = null;
        if (serviceLevel != null) {
            List<ProblemBody.Violation> v = new ArrayList<>();
            only = HubDtos.parseLevel(v, serviceLevel);
            if (!v.isEmpty()) {
                throw HubDtos.badRequest(v);
            }
        }
        ServiceLevel filter = only;
        return new HubAvailabilityDto(hub.availability(Caller.current().tenantId()).stream()
                .filter(a -> filter == null || a.serviceLevel() == filter)
                .map(ServiceLevelAvailabilityDto::of).toList(), clock.instant());
    }

    private static ResponseEntity<HubProblemDto> problem(HubProblemDto body) {
        return ResponseEntity.status(body.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }
}
