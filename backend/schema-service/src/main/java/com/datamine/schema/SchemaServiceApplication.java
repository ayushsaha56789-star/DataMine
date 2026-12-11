package com.datamine.schema;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Schema sync: dialects, the type-mapping matrix, custom mapping rules, plan, apply and history. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SchemaServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(SchemaServiceApplication.class, args);
    }
}
