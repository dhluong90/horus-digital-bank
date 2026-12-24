package com.horus.bap.payments.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

/** {@code GET /limit-counters} names the customer in its query (#628), so an access log must never write a query: no {@code %r}, no {@code %q}. */
class AccessLogPatternTest {

    @Test
    void theAccessLogWritesThePathAndNeverTheQuery() throws IOException {
        Object pattern = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml")).stream()
            .map(s -> s.getProperty("server.tomcat.accesslog.pattern")).filter(java.util.Objects::nonNull).findFirst().orElseThrow();

        assertThat(pattern.toString()).contains("%U").doesNotContain("%r", "%q").isNotIn("common", "combined");
    }
}
