package com.datamine.common.config;

import com.datamine.common.observability.TraceIdHeaderFilter;
import com.datamine.common.web.GlobalExceptionHandler;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/**
 * Problem-detail error handling, the trace id on every answer, and the OpenAPI description (Swagger UI at
 * {@code /swagger-ui.html}).
 */
@AutoConfiguration
public class DatamineWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    /**
     * Right after Spring Boot's observation filter ({@code HIGHEST_PRECEDENCE + 1}), which starts the request's span:
     * before the security filters, so refused requests carry the id too.
     */
    @Bean
    public FilterRegistrationBean<TraceIdHeaderFilter> traceIdHeaderFilter() {
        FilterRegistrationBean<TraceIdHeaderFilter> registration =
                new FilterRegistrationBean<>(new TraceIdHeaderFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenAPI datamineOpenApi(@Value("${spring.application.name:datamine}") String applicationName) {
        return new OpenAPI()
                .info(new Info()
                        .title("DataMine " + applicationName)
                        .version("1.0")
                        .description("Call through the API gateway (http://localhost:8080) with a Bearer token "
                                + "from POST /api/auth/login."))
                .components(new Components()
                        .addSecuritySchemes(
                                "bearer",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
