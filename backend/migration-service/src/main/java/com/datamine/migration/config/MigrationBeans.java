package com.datamine.migration.config;

import org.springframework.boot.batch.autoconfigure.BatchTaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class MigrationBeans {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * Runs migration jobs in the background (Spring Boot hands it to the JobOperator), so starting one returns at
     * once. At most {@code maxConcurrentJobs} run together; the others wait in the queue as QUEUED.
     */
    @Bean
    @BatchTaskExecutor
    ThreadPoolTaskExecutor migrationJobExecutor(MigrationProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Math.max(1, properties.maxConcurrentJobs()));
        executor.setMaxPoolSize(Math.max(1, properties.maxConcurrentJobs()));
        executor.setThreadNamePrefix("migration-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        // the run continues the trace of the request (or schedule) that started it: same trace id in its log lines
        executor.setTaskDecorator(new ContextPropagatingTaskDecorator());
        return executor;
    }
}
