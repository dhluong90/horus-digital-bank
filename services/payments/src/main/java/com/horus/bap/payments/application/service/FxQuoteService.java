package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.FxQuoteUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.FxQuoteStore;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The firm quote before an overseas payment is confirmed (#333). The hub is asked outside any transaction (ADR-0010); the quote is kept
 * in one short transaction. The corridor cap is read on the converted amount, the figure the hub reads it on, so a quote over the
 * cap is never stored and never shown. A refusal is final for that amount: no splitting, and no other route chosen for the customer.
 */
public class FxQuoteService implements FxQuoteUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(FxQuoteService.class);

    private final OverseasPolicy policy;
    private final OrderV2Policy orders;
    private final PaymentHub hub;
    private final CoreAccounts accounts;
    private final FxQuoteStore quotes;
    private final Transactions tx;
    private final Clock clock;
    private final Duration retention;
    private final ZoneId zone;

    public FxQuoteService(OverseasPolicy policy, OrderV2Policy orders, PaymentHub hub, CoreAccounts accounts, FxQuoteStore quotes,
                          Transactions tx, Clock clock, Duration retention, ZoneId zone) {
        this.policy = policy;
        this.orders = orders;
        this.hub = hub;
        this.accounts = accounts;
        this.quotes = quotes;
        this.tx = tx;
        this.clock = clock;
        this.retention = retention;
        this.zone = zone;
    }

    @Override
    public List<OverseasPolicy.Corridor> corridors() {
        List<OverseasPolicy.Corridor> all = new ArrayList<>(policy.corridors().values());
        all.sort(Comparator.comparing(OverseasPolicy.Corridor::name));
        return all;
    }

    @Override
    public FxQuote quote(Ask a) {
        String level = orders.serviceLevel(a.paymentType()).orElseThrow(() -> ProblemException.unprocessable("PAYMENT_TYPE_UNKNOWN",
                "Unknown payment type", "Payment type " + a.paymentType() + " is not in the bank profile."));
        if (orders.inactiveTypes().contains(a.paymentType())) {
            throw ProblemException.unprocessable("PAYMENT_TYPE_INACTIVE", "Payment type switched off", "Payment type " + a.paymentType() + " is not active.");
        }
        String route = policy.routeOf(level).orElseThrow(() -> ProblemException.unprocessable("FX_QUOTE_NOT_APPLICABLE",
                "No quote for this payment", "Payment type " + a.paymentType() + " is not an overseas payment."));
        OverseasPolicy.Corridor corridor = policy.corridor(a.country()).orElseThrow(OverseasOrders::corridorNotAvailable);
        OverseasPolicy.Route rules = corridor.routes().get(route);
        if (rules == null) {
            throw OverseasOrders.corridorNotAvailable();
        }
        if (!corridor.currency().equals(a.creditAmount().currency().getCurrencyCode())) {
            throw ProblemException.unprocessable("FX_PAIR_NOT_SUPPORTED", "No rate for this amount",
                    corridor.name() + " is paid in " + corridor.currency() + ".");
        }
        AccountFacts account = ownAccount(a);
        Instant now = clock.instant();
        if (quotes.countOpen(a.tenantId(), a.partyId(), now) >= policy.maxOpenQuotes()) {
            throw tooMany(); // an early answer before the hub is asked; the binding check is the locked one when the quote is stored
        }
        PaymentHub.QuoteOutcome outcome;
        try {
            outcome = hub.requestFxQuote(a.tenantId(), new PaymentHub.QuoteRequest(level, a.creditAmount(), account.currency(), a.partyId(),
                    a.debtorAccountId()));
        } catch (PaymentHub.HubTimeout e) {
            throw new ProblemException(504, "HUB_TIMEOUT", "The payment hub did not answer", "No quote was given. Ask again.");
        } catch (PaymentHub.HubDown e) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "The payment hub is unavailable; no quote was given. Ask again.");
        }
        if (outcome instanceof PaymentHub.QuoteRefused r) {
            throw refusal(r, corridor, rules);
        }
        PaymentHub.HubQuote q = ((PaymentHub.Quoted) outcome).quote();
        requireUsable(q, level, a, account);
        if (OverseasOrders.overCap(rules, q.convertedAmount())) {
            throw capExceeded(corridor, rules);
        }
        requireBankTariff(q, rules, now);
        // The route's hold (D-133) is never exceeded: a hub that keeps a quote longer is held to the bank's figure.
        Instant expiresAt = rules.quoteValidity() == null ? q.expiresAt() : min(q.expiresAt(), q.quotedAt().plus(rules.quoteValidity()));
        FxQuote quote = new FxQuote(a.tenantId(), q.quoteId(), a.partyId(), a.debtorAccountId(), level, a.country(), q.amount(),
                q.convertedAmount(), q.rate(), q.displayRate(), q.feeOptions(), q.quotedAt(), expiresAt, null);
        boolean stored = tx.inTransaction(() -> {
            quotes.purgeLapsed(a.tenantId(), now.minus(retention));
            return quotes.insertBelowCeiling(quote, now, policy.maxOpenQuotes());
        });
        if (!stored) {
            throw tooMany();
        }
        return quote;
    }

    private static ProblemException tooMany() {
        return new ProblemException(429, "FX_QUOTE_RATE_LIMITED", "Too many quotes", "Wait for a quote you hold to lapse, or use it.");
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    /**
     * The fee the bank's table holds for each way of bearing the charges, on the business date, is the fee the customer is shown. A hub
     * that quotes another figure is not used: the customer is never shown a price the bank did not set (D-134). A route with no table
     * (or no row in force for an option) takes the hub's figure.
     */
    private void requireBankTariff(PaymentHub.HubQuote q, OverseasPolicy.Route rules, Instant now) {
        var date = now.atZone(zone).toLocalDate();
        for (FxQuote.FeeOption o : q.feeOptions()) {
            var row = rules.feeFor(o.chargeBearer(), date);
            if (row.isPresent() && !row.get().fee().equals(o.fee())) {
                LOG.warn("hub quote {} charges {} {} for {}; the bank's table says {}; not used", q.quoteId(), o.fee().currency(),
                        o.fee().amount(), o.chargeBearer(), row.get().fee().amount());
                throw ProblemException.unavailable("HUB_UNAVAILABLE", "The payment hub gave a quote that does not match the bank's fees. Ask again.");
            }
        }
    }

    /** The debit account is the party's own and can be read; anything else is "not found", so no account of another customer is confirmed. */
    private AccountFacts ownAccount(Ask a) {
        AccountFacts facts;
        try {
            facts = accounts.facts(a.tenantId(), a.debtorAccountId()).orElse(null);
        } catch (CoreAccounts.CoreUnavailable e) {
            LOG.warn("quote not given: the core could not read the account ({})", e.getMessage());
            throw ProblemException.unavailable("CORE_UNAVAILABLE", "The account could not be read; no quote was given. Ask again.");
        }
        if (facts == null || !a.partyId().equals(facts.partyId())) {
            throw ProblemException.notFound("ACCOUNT_NOT_FOUND", "Account not found.");
        }
        return facts;
    }

    /** A quote the hub gave for another amount, level or currency is not used: it could not be the one the customer asked for. */
    private static void requireUsable(PaymentHub.HubQuote q, String level, Ask a, AccountFacts account) {
        boolean ok = level.equals(q.serviceLevel()) && a.creditAmount().equals(q.amount()) && !q.feeOptions().isEmpty()
                && q.feeOptions().stream().allMatch(o -> o.total().currency().getCurrencyCode().equals(account.currency()))
                && q.convertedAmount().currency().getCurrencyCode().equals(account.currency()) && q.expiresAt().isAfter(q.quotedAt());
        if (!ok) {
            LOG.warn("hub quote {} does not fit the question that was asked; not used", q.quoteId());
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "The payment hub gave an unusable quote. Ask again.");
        }
    }

    private static ProblemException refusal(PaymentHub.QuoteRefused r, OverseasPolicy.Corridor c, OverseasPolicy.Route rules) {
        return switch (r.code()) {
            case "CORRIDOR_CAP_EXCEEDED" -> capExceeded(c, rules);
            case "FX_PAIR_NOT_SUPPORTED" -> ProblemException.unprocessable("FX_PAIR_NOT_SUPPORTED", "No rate for this amount",
                    "The bank does not quote this currency pair now.");
            default -> ProblemException.unprocessable("FX_QUOTE_REFUSED", "No quote", "The bank did not give a quote.");
        };
    }

    /** A refusal with the cap shown (D-132): the customer is told what can be sent in one payment, and nothing is split. */
    static ProblemException capExceeded(OverseasPolicy.Corridor c, OverseasPolicy.Route rules) {
        String cap = rules.cap() == null ? null : rules.cap().currency().getCurrencyCode() + " " + rules.cap().amount().toPlainString();
        String detail = cap == null ? "That is over the limit for " + c.name() + "."
                : "That is over the limit for " + c.name() + ". You can send up to " + cap + " in one payment.";
        return new ProblemException(422, "CORRIDOR_CAP_EXCEEDED", "Over the corridor limit", detail,
                cap == null ? List.of() : List.of(new ProblemBody.Violation("amount", "CORRIDOR_CAP_EXCEEDED", "cap " + cap)));
    }
}
