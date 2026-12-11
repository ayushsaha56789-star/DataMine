package com.datamine.schema.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class SchemaBeans {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
