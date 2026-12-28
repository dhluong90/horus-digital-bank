package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.StartedRequests;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Reads {@code prc_idempotency} as the shared request-key library writes it: a claim is IN_PROGRESS until its answer is stored. */
public class JdbcStartedRequests implements StartedRequests {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcStartedRequests(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private record Row(String status, String body) {
    }

    @Override
    public Optional<Kept> find(String tenantId, String operation, String requestKey) {
        return jdbc.sql("SELECT status, response_body FROM prc_idempotency WHERE tenant_id = ? AND operation = ? AND idem_key = ?")
                .params(tenantId, operation, requestKey)
                .query((rs, n) -> new Row(rs.getString("status"), rs.getString("response_body"))).optional()
                .map(r -> new Kept("COMPLETED".equals(r.status()), paymentIdOf(r.body())));
    }

    private String paymentIdOf(String body) {
        if (body == null) {
            return null;
        }
        try {
            JsonNode id = json.readTree(body).get("paymentId");
            return id != null && id.isString() ? id.asString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
