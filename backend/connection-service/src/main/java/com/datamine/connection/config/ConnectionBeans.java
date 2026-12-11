package com.datamine.connection.config;

import com.datamine.common.config.DatamineProperties;
import com.datamine.connection.crypto.SecretCipher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class ConnectionBeans {

    private static final Logger log = LoggerFactory.getLogger(ConnectionBeans.class);

    @Bean
    SecretCipher secretCipher(ConnectionProperties properties) {
        String key = properties.encryptionKey();
        if (key != null && key.contains(DatamineProperties.DEV_MARKER)) {
            log.warn("Saved database passwords are encrypted with the built-in development key. Set"
                    + " DATAMINE_ENCRYPTION_KEY (for example: openssl rand -base64 32) before storing real passwords.");
        }
        return new SecretCipher(key);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
