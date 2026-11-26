package com.horus.bap.ledger.adapter.out.core;

import com.horus.bap.ledger.application.port.out.DownstreamPingPort;
import com.horus.bap.ledger.domain.model.PingReply;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls core one layer below. The base URL comes from CORE_URL; timeouts are short, no retry (T-08). */
@Component
class HttpDownstreamPing implements DownstreamPingPort {

    private final RestClient client;

    HttpDownstreamPing(@Value("${CORE_URL:http://localhost:9090}") String baseUrl) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public PingReply ping() {
        return client.get().uri("/core/v1/ping").retrieve().body(PingReply.class);
    }
}
