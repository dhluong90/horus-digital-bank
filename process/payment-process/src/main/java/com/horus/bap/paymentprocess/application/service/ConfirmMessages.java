package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.port.out.DownstreamRejectedException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The two messages about a payment that waits to be confirmed (#716, D-155). They carry no amount, payee, reason or link. Each is sent once per
 * payment (one key), and one that cannot be sent is logged: a message never stops a payment.
 */
public class ConfirmMessages {

    /** What the customer is told. */
    public enum Kind { WAITING, NOT_CONFIRMED }

    /** How one message is sent: channel, template of the notification adapter, and the words. */
    public record Message(String channel, String template, String text) {
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private static final Logger LOG = LoggerFactory.getLogger(ConfirmMessages.class);

    private final CustomerGateway customers;
    private final Map<Kind, Message> messages;
    private final List<Duration> retryBackoffs;
    private final Sleeper sleeper;

    public ConfirmMessages(CustomerGateway customers, Map<Kind, Message> messages, List<Duration> retryBackoffs, Sleeper sleeper) {
        this.customers = Objects.requireNonNull(customers);
        this.messages = Map.copyOf(messages);
        this.retryBackoffs = List.copyOf(retryBackoffs);
        this.sleeper = Objects.requireNonNull(sleeper);
    }

    public void tell(String tenantId, String customerId, String paymentId, Kind kind) {
        Message m = messages.get(kind);
        var command = new AlertCommand(customerId, m.channel(), "PAYMENT_" + kind, m.template(), m.text(), null, null, null);
        String key = paymentId + ":confirm-message:" + kind;
        for (int attempt = 0; ; attempt++) {
            try {
                customers.sendAlert(tenantId, key, command);
                return;
            } catch (DownstreamRejectedException e) {
                LOG.warn("the {} message of payment {} was refused and is not sent", kind, paymentId);
                return;
            } catch (RuntimeException e) {
                if (attempt >= retryBackoffs.size()) {
                    LOG.warn("the {} message of payment {} could not be sent", kind, paymentId);
                    return;
                }
            }
            try {
                sleeper.sleep(retryBackoffs.get(attempt));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
