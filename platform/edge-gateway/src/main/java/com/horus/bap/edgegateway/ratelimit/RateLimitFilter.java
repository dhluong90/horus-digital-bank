package com.horus.bap.edgegateway.ratelimit;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Per-caller limits on the channel routes (AP-18): commands (POST) and queries (GET) have separate budgets per
 * minute. The caller is the device id header, else the client address; the user id replaces it once the edge
 * validates tokens. The answer is a problem document with Retry-After.
 */
@Component
class RateLimitFilter implements GlobalFilter, Ordered {

    private final FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(Clock.systemUTC(), 60_000);
    private final int commandsPerMinute;
    private final int queriesPerMinute;

    RateLimitFilter(@Value("${edge.rate-limit.commands-per-minute:10}") int commandsPerMinute,
                    @Value("${edge.rate-limit.queries-per-minute:60}") int queriesPerMinute) {
        this.commandsPerMinute = commandsPerMinute;
        this.queriesPerMinute = queriesPerMinute;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var request = exchange.getRequest();
        boolean command = HttpMethod.POST.equals(request.getMethod());
        String caller = request.getHeaders().getFirst("X-Device-Id");
        if (caller == null || caller.isBlank()) {
            var address = request.getRemoteAddress();
            caller = address == null ? "unknown" : address.getAddress().getHostAddress();
        }
        long wait = limiter.tryAcquire((command ? "cmd:" : "qry:") + caller, command ? commandsPerMinute : queriesPerMinute);
        if (wait == 0) {
            return chain.filter(exchange);
        }
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().set("Retry-After", Long.toString(wait));
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        String body = "{\"type\":\"about:blank\",\"title\":\"Too many requests\",\"status\":429,\"code\":\"RATE_LIMITED\","
            + "\"detail\":\"Retry after " + wait + " seconds\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
