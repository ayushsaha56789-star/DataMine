package com.datamine.connection;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Connection profiles with encrypted passwords, connection tests, the metadata explorer and data preview. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ConnectionServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConnectionServiceApplication.class, args);
    }
}
