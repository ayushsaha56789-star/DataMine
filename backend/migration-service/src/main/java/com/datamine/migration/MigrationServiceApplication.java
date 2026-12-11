package com.datamine.migration;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Data migrations as Spring Batch jobs: parallel table copies with transforms, progress, stop and resume. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MigrationServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MigrationServiceApplication.class, args);
    }
}
