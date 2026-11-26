package @PKG@.adapter.out.@DSPKG@;

import @PKG@.application.port.out.DownstreamPingPort;
import @PKG@.domain.model.PingReply;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls @DSNAME@ one layer below. The base URL comes from @DSENV@; timeouts are short, no retry (T-08). */
@Component
class HttpDownstreamPing implements DownstreamPingPort {

    private final RestClient client;

    HttpDownstreamPing(@Value("${@DSPROP@}") String baseUrl) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public PingReply ping() {
        return client.get().uri("@DSPATH@").retrieve().body(PingReply.class);
    }
}
