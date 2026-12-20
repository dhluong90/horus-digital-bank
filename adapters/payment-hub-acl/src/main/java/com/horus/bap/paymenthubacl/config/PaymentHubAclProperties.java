package com.horus.bap.paymenthubacl.config;

import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code acl.paymentHub} of the bank profile (D-079): which service and which backend speak to the bank's hub.
 *
 * @param service         the ACL service name, {@code payment-hub-acl}
 * @param backend         the backend: {@code simulated} (MVP); later one per hub family, for example {@code aci}
 * @param validUntilGrace clock-skew grace on {@code validUntil} before a {@code NOT_FOUND} can be final (D-083, default 60 s)
 * @param pollInterval    how often the poller runs, and the first wait before an open order of a poll-only hub is
 *                        polled; the wait doubles each time a poll learns nothing new (default 2 s)
 * @param pollMaxInterval the longest wait between two polls of one order of a poll-only hub (default 5 min)
 * @param pushRecheck     the wait between two safety-net polls of one order of a hub that pushes statuses (default 10 min)
 * @param pollBatch       open orders polled per round, shared fairly across tenants (default 100)
 * @param reportSnapshotLifetime how long a daily order report snapshot lives from its creation, 1 to 30 minutes (default 15)
 * @param trackingHiddenSteps hub tracking steps the ACL drops and never reports: screening and compliance holds (D-137)
 */
@Validated
@ConfigurationProperties("acl.payment-hub")
public record PaymentHubAclProperties(@NotBlank String service, @NotBlank String backend, Duration validUntilGrace,
                                      Duration pollInterval, Duration pollMaxInterval, Duration pushRecheck,
                                      @Positive Integer pollBatch, Duration reportSnapshotLifetime,
                                      Set<String> trackingHiddenSteps) {

    public PaymentHubAclProperties {
        validUntilGrace = validUntilGrace == null ? Duration.ofSeconds(60) : validUntilGrace;
        pollInterval = pollInterval == null ? Duration.ofSeconds(2) : pollInterval;
        pollMaxInterval = pollMaxInterval == null ? Duration.ofMinutes(5) : pollMaxInterval;
        pushRecheck = pushRecheck == null ? Duration.ofMinutes(10) : pushRecheck;
        pollBatch = pollBatch == null ? 100 : pollBatch;
        reportSnapshotLifetime = reportSnapshotLifetime == null ? Duration.ofMinutes(15) : reportSnapshotLifetime;
        trackingHiddenSteps = trackingHiddenSteps == null ? Set.of("ON_HOLD", "SCREENING", "COMPLIANCE_HOLD", "AML_REVIEW", "SANCTIONS_HOLD")
                : Set.copyOf(trackingHiddenSteps);
    }

    public PollSchedule pollSchedule() {
        return new PollSchedule(pollInterval, pollMaxInterval, pushRecheck, pollBatch);
    }
}
