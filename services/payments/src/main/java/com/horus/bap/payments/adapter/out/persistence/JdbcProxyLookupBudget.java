package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One row per party and tenant holds the current window and its count. The upsert takes the row lock, so concurrent
 * lookups of one party are counted exactly; an older window never resets a newer one. Runs in its own transaction.
 */
public class JdbcProxyLookupBudget implements ProxyLookupBudget {

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcProxyLookupBudget(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public int recordAttempt(String tenantId, String partyId, Instant windowStart) {
        Integer used = tx.execute(status -> jdbc.sql("""
                INSERT INTO pay_proxy_lookup_budget (tenant_id, party_id, window_start, used)
                VALUES (?, ?, ?, 1)
                ON CONFLICT (tenant_id, party_id) DO UPDATE
                   SET used = CASE WHEN EXCLUDED.window_start > pay_proxy_lookup_budget.window_start THEN 1
                                   ELSE pay_proxy_lookup_budget.used + 1 END,
                       window_start = GREATEST(EXCLUDED.window_start, pay_proxy_lookup_budget.window_start)
                RETURNING used
                """)
            .params(tenantId, partyId, Timestamp.from(windowStart))
            .query(Integer.class)
            .single());
        return used == null ? Integer.MAX_VALUE : used;
    }
}
