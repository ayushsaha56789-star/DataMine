package com.datamine.common.config;

import com.datamine.common.security.InternalKeyFilter;
import com.datamine.common.security.JwtClaims;
import com.datamine.common.security.ProblemSecurityHandlers;
import com.datamine.common.security.RunAsTokenFilter;
import com.datamine.common.web.ProblemWriter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.ObjectMapper;

/**
 * Stateless JWT security for every DataMine servlet service: tokens issued by auth-service are verified locally
 * (HS256, issuer, expiry); their {@code perms} claim becomes the authorities checked by
 * {@code @PreAuthorize("hasAuthority('...')")}. Runs before Spring Boot's own security auto-configuration so the
 * defaults (generated password, form login) never apply.
 */
@AutoConfiguration(
        beforeName = {
            "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
            "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
            "org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration",
            "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration"
        })
@EnableMethodSecurity
@EnableConfigurationProperties(DatamineProperties.class)
public class DatamineSecurityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DatamineSecurityAutoConfiguration.class);

    private static final String[] ALWAYS_PUBLIC = {
        "/actuator/health",
        "/actuator/health/**",
        "/actuator/info",
        "/v3/api-docs/**",
        "/swagger-ui/**",
        "/swagger-ui.html",
        "/error"
    };

    @Bean
    @ConditionalOnMissingBean
    public ProblemWriter problemWriter(ObjectMapper objectMapper) {
        return new ProblemWriter(objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public JwtDecoder jwtDecoder(DatamineProperties properties) {
        DatamineProperties.Security security = properties.getSecurity();
        if (security.getJwtSecret() != null && security.getJwtSecret().contains(DatamineProperties.DEV_MARKER)) {
            log.warn("Using the built-in development JWT secret. Set DATAMINE_JWT_SECRET outside local development.");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(JwtClaims.signingKey(security.getJwtSecret()))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(security.getIssuer()));
        return decoder;
    }

    @Bean
    @ConditionalOnMissingBean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter permissions = new JwtGrantedAuthoritiesConverter();
        permissions.setAuthoritiesClaimName(JwtClaims.PERMISSIONS);
        permissions.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(permissions);
        return converter;
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    public SecurityFilterChain datamineSecurityFilterChain(
            HttpSecurity http,
            DatamineProperties properties,
            JwtAuthenticationConverter jwtAuthenticationConverter,
            ProblemWriter problemWriter)
            throws Exception {
        DatamineProperties.Security security = properties.getSecurity();
        if (security.getInternalKey() != null && security.getInternalKey().contains(DatamineProperties.DEV_MARKER)) {
            log.warn(
                    "Using the built-in development internal key. Set DATAMINE_INTERNAL_KEY outside local development.");
        }
        ProblemSecurityHandlers handlers = new ProblemSecurityHandlers(problemWriter);
        String[] publicPaths = security.getPublicPaths().toArray(String[]::new);

        http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(ALWAYS_PUBLIC).permitAll();
                    if (publicPaths.length > 0)
                        auth.requestMatchers(publicPaths).permitAll();
                    auth.anyRequest().authenticated();
                })
                .oauth2ResourceServer(
                        oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                                .authenticationEntryPoint(handlers)
                                .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))
                .addFilterBefore(
                        new InternalKeyFilter(security.getInternalKey(), problemWriter),
                        BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new RunAsTokenFilter(problemWriter), BearerTokenAuthenticationFilter.class);
        return http.build();
    }
}
