package com.horus.bap.customer.adapter.out.notify;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("customer.notify")
public record NotifyProperties(String url, Duration connectTimeout, Duration readTimeout) {

    public NotifyProperties {
        if (url == null || url.isBlank()) {
            url = "http://localhost:9091";
        }
        if (connectTimeout == null) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null) {
            readTimeout = Duration.ofSeconds(5);
        }
    }
}
