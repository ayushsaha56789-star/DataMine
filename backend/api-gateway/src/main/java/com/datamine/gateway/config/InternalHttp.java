package com.datamine.gateway.config;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import java.time.Duration;

/**
 * The gateway's own calls to DataMine's services (session checks, health): plain HTTP, or with TLS between the
 * services ({@code DATAMINE_INTERNAL_TLS=on}) HTTPS that trusts the installation's certificate authority. Host names
 * are checked against the certificate. The routes to the services get the same from the gateway's HTTP client
 * settings ({@code spring.cloud.gateway.server.webflux.httpclient.ssl}).
 */
public final class InternalHttp {

    private final SslContext tls;

    private InternalHttp(SslContext tls) {
        this.tls = tls;
    }

    public static InternalHttp plain() {
        return new InternalHttp(null);
    }

    public static InternalHttp trusting(TrustManagerFactory trust) throws SSLException {
        return new InternalHttp(
                SslContextBuilder.forClient().trustManager(trust).build());
    }

    /** True when the services answer HTTPS. */
    public boolean secure() {
        return tls != null;
    }

    public WebClient client(Duration connectTimeout, Duration responseTimeout) {
        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) connectTimeout.toMillis())
                .responseTimeout(responseTimeout);
        if (tls != null) http = http.secure(spec -> spec.sslContext(tls));
        return WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(http))
                .build();
    }
}
