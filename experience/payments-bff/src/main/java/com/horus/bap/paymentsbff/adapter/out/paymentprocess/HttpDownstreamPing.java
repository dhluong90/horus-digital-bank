package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import com.horus.bap.paymentsbff.application.port.out.DownstreamPingPort;
import com.horus.bap.paymentsbff.domain.model.PingReply;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls payment-process one layer below. The base URL comes from PAYMENT_PROCESS_URL; timeouts are short, no retry (T-08). */
@Component
class HttpDownstreamPing implements DownstreamPingPort {

    private final RestClient client;

    HttpDownstreamPing(@Value("${PAYMENT_PROCESS_URL:http://localhost:8081}") String baseUrl) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public PingReply ping() {
        return client.get().uri("/process/v1/ping").retrieve().body(PingReply.class);
    }
}
