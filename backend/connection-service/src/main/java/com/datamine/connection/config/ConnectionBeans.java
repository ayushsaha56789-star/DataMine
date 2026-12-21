package com.datamine.connection.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class ConnectionBeans {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
