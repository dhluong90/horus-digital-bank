package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Dead letters of the alert consumer in {@code prc_alert_dead_letter}, like the rule-decision outbox keeps its dead rows (#329). */
public class JdbcAlertDeadLetters implements AlertDeadLetters {

    static final String DEAD = "payment.alert_notify.dead";
    static final String RETRY = "payment.alert_notify.retry";
    private static final Logger LOG = LoggerFactory.getLogger(JdbcAlertDeadLetters.class);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final MeterRegistry metrics;

    public JdbcAlertDeadLetters(JdbcClient jdbc, Clock clock, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public void park(String tenantId, String eventId, String kind, String reason) {
        jdbc.sql("INSERT INTO prc_alert_dead_letter (tenant_id, event_id, kind, reason, parked_at) VALUES (:t, :e, :k, :r, :now)")
                .param("t", tenantId).param("e", eventId).param("k", kind).param("r", reason)
                .param("now", Timestamp.from(clock.instant())).update();
        metrics.counter(DEAD, "reason", reason).increment();
        LOG.error("alert event parked in dead letter: reason={} id={} type=payments.alert.raised.v1 tenant={}", reason, eventId, tenantId);
    }

    @Override
    public void retried() {
        metrics.counter(RETRY).increment();
    }
}
