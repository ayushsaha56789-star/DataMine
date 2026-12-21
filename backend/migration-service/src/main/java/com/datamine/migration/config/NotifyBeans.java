package com.datamine.migration.config;

import com.datamine.migration.service.UrlGuard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;

@Configuration(proxyBeanMethods = false)
public class NotifyBeans {

    @Bean
    UrlGuard webhookUrlGuard(NotifyProperties properties) {
        return new UrlGuard(properties.webhookAllowedHosts());
    }

    /** Never follows redirects: a receiver could otherwise send a webhook on to an address the guard refuses. */
    @Bean
    HttpClient webhookHttpClient(NotifyProperties properties) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.webhookConnectTimeout())
                .build();
    }
}
