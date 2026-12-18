package com.datamine.migration.config;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.migration.service.UrlGuard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;

@Configuration(proxyBeanMethods = false)
public class NotifyBeans {

    private static final Logger log = LoggerFactory.getLogger(NotifyBeans.class);

    static final String DEV_KEY = "dev-only-encryption-key-change-me";

    /** The same cipher and key as connection-service: webhook addresses and secrets are stored encrypted. */
    @Bean
    SecretCipher webhookCipher(NotifyProperties properties) {
        String key = properties.encryptionKey();
        if (key == null || key.isBlank() || DEV_KEY.equals(key.trim())) {
            log.warn("Using the built-in development encryption key for webhooks. Set DATAMINE_ENCRYPTION_KEY outside"
                    + " local development.");
            key = DEV_KEY;
        }
        return new SecretCipher(key);
    }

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
