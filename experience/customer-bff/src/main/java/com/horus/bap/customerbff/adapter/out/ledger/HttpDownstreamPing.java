package com.horus.bap.customerbff.adapter.out.ledger;

import com.horus.bap.customerbff.application.port.out.DownstreamPingPort;
import com.horus.bap.customerbff.domain.model.PingReply;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls ledger one layer below. The base URL comes from LEDGER_URL; timeouts are short, no retry (T-08). */
@Component
class HttpDownstreamPing implements DownstreamPingPort {

    private final RestClient client;

    HttpDownstreamPing(@Value("${LEDGER_URL:http://localhost:8083}") String baseUrl) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public PingReply ping() {
        return client.get().uri("/api/v1/ping").retrieve().body(PingReply.class);
    }
}
