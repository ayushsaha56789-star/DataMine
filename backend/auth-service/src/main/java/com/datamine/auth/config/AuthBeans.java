package com.datamine.auth.config;

import com.datamine.common.config.DatamineProperties;
import com.datamine.common.security.JwtClaims;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class AuthBeans {

    /** BCrypt, stored with an {@code {bcrypt}} prefix so the algorithm can be upgraded later. */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** Signs tokens with the same HS256 key every service verifies with. */
    @Bean
    public JwtEncoder jwtEncoder(DatamineProperties properties) {
        return NimbusJwtEncoder.withSecretKey(
                        JwtClaims.signingKey(properties.getSecurity().getJwtSecret()))
                .algorithm(MacAlgorithm.HS256)
                .build();
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
