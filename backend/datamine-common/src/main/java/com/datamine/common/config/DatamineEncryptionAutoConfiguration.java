package com.datamine.common.config;

import com.datamine.common.crypto.EncryptionProperties;
import com.datamine.common.crypto.SecretCipher;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * The cipher for saved secrets, in the services that keep some (connection-service, migration-service: they list
 * encryption-key in {@code datamine.keys.needed}, so datamine-keys sets {@code datamine.encryption.key}).
 */
@AutoConfiguration
@ConditionalOnProperty("datamine.encryption.key")
@EnableConfigurationProperties(EncryptionProperties.class)
public class DatamineEncryptionAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SecretCipher secretCipher(EncryptionProperties properties) {
        return new SecretCipher(properties.key(), properties.oldKeys());
    }
}
