package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.FxQuoteStore;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class JdbcFxQuoteStore implements FxQuoteStore {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcFxQuoteStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(FxQuote q) {
        List<java.util.Map<String, Object>> options = new ArrayList<>();
        for (FxQuote.FeeOption o : q.options()) {
            options.add(java.util.Map.of("chargeBearer", o.chargeBearer(),
                    "feeCurrency", o.fee().currency().getCurrencyCode(), "feeMinor", o.fee().minorUnits(),
                    "totalCurrency", o.total().currency().getCurrencyCode(), "totalMinor", o.total().minorUnits(),
                    "estimate", o.estimate()));
        }
        FxQuote.DisplayRate d = q.displayRate();
        jdbc.sql("""
                INSERT INTO pay_fx_quote (tenant_id, quote_id, party_id, debtor_account_id, service_level, country, credit_currency,
                    credit_minor, debit_currency, converted_minor, rate, display_base, display_quote, display_rate, fee_options,
                    quoted_at, expires_at, payment_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)""")
                .params(q.tenantId(), q.quoteId(), q.partyId(), q.debtorAccountId(), q.serviceLevel(), q.country(),
                        q.creditAmount().currency().getCurrencyCode(), q.creditAmount().minorUnits(),
                        q.convertedAmount().currency().getCurrencyCode(), q.convertedAmount().minorUnits(), q.rate(),
                        d == null ? null : d.baseCurrency(), d == null ? null : d.quoteCurrency(), d == null ? null : d.value(),
                        json.writeValueAsString(options), Timestamp.from(q.quotedAt()), Timestamp.from(q.expiresAt()), q.paymentId())
                .update();
    }

    @Override
    public boolean insertBelowCeiling(FxQuote q, Instant now, int max) {
        // Held until the transaction ends; the same party's other quote waits here, then counts this one.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("pay_fx_quote|" + q.tenantId() + "|" + q.partyId())
                .query().singleValue();
        if (countOpen(q.tenantId(), q.partyId(), now) >= max) {
            return false;
        }
        insert(q);
        return true;
    }

    @Override
    public Optional<FxQuote> find(String tenantId, String quoteId) {
        return jdbc.sql("SELECT * FROM pay_fx_quote WHERE tenant_id = ? AND quote_id = ?").params(tenantId, quoteId)
                .query(this::map).optional();
    }

    @Override
    public Optional<FxQuote> findForUpdate(String tenantId, String quoteId) {
        return jdbc.sql("SELECT * FROM pay_fx_quote WHERE tenant_id = ? AND quote_id = ? FOR UPDATE").params(tenantId, quoteId)
                .query(this::map).optional();
    }

    @Override
    public boolean bind(String tenantId, String quoteId, String paymentId, Instant at) {
        return jdbc.sql("UPDATE pay_fx_quote SET payment_id = ?, bound_at = ? WHERE tenant_id = ? AND quote_id = ? AND payment_id IS NULL")
                .params(paymentId, Timestamp.from(at), tenantId, quoteId).update() == 1;
    }

    @Override
    public Optional<FxQuote> findByPayment(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_fx_quote WHERE tenant_id = ? AND payment_id = ?").params(tenantId, paymentId)
                .query(this::map).optional();
    }

    @Override
    public int countOpen(String tenantId, String partyId, Instant now) {
        return jdbc.sql("SELECT count(*) FROM pay_fx_quote WHERE tenant_id = ? AND party_id = ? AND payment_id IS NULL AND expires_at > ?")
                .params(tenantId, partyId, Timestamp.from(now)).query(Integer.class).single();
    }

    @Override
    public int purgeLapsed(String tenantId, Instant before) {
        return jdbc.sql("DELETE FROM pay_fx_quote WHERE tenant_id = ? AND payment_id IS NULL AND expires_at < ?")
                .params(tenantId, Timestamp.from(before)).update();
    }

    private FxQuote map(ResultSet r, int row) throws SQLException {
        List<FxQuote.FeeOption> options = new ArrayList<>();
        JsonNode arr = json.readTree(r.getString("fee_options"));
        for (JsonNode o : arr) {
            options.add(new FxQuote.FeeOption(o.get("chargeBearer").asString(),
                    Money.ofMinor(o.get("feeCurrency").asString(), o.get("feeMinor").asLong()),
                    Money.ofMinor(o.get("totalCurrency").asString(), o.get("totalMinor").asLong()), o.get("estimate").asBoolean()));
        }
        String base = r.getString("display_base");
        FxQuote.DisplayRate display = base == null ? null
                : new FxQuote.DisplayRate(base, r.getString("display_quote"), r.getString("display_rate"));
        return new FxQuote(r.getString("tenant_id"), r.getString("quote_id"), r.getString("party_id"), r.getString("debtor_account_id"),
                r.getString("service_level"), r.getString("country"),
                Money.ofMinor(r.getString("credit_currency"), r.getLong("credit_minor")),
                Money.ofMinor(r.getString("debit_currency"), r.getLong("converted_minor")), r.getString("rate"), display, options,
                r.getTimestamp("quoted_at").toInstant(), r.getTimestamp("expires_at").toInstant(), r.getString("payment_id"));
    }
}
