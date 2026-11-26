package com.horus.bap.edgegateway.filter;

import java.util.UUID;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** Sets a correlation id on the way in (T-09) and marks every response as served by the edge. */
@Component
class EdgeHeadersFilter implements GlobalFilter, Ordered {

    static final String CORRELATION_ID = "X-Correlation-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(CORRELATION_ID);
        String correlationId = incoming == null || incoming.isBlank() ? UUID.randomUUID().toString() : incoming;
        var request = exchange.getRequest().mutate().header(CORRELATION_ID, correlationId).build();
        exchange.getResponse().getHeaders().set(CORRELATION_ID, correlationId);
        exchange.getResponse().getHeaders().set("X-Served-By", "edge-gateway");
        return chain.filter(exchange.mutate().request(request).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
