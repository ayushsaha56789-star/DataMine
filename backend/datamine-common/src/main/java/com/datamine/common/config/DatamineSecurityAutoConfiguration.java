package com.datamine.common.config;

import com.datamine.common.security.InternalKeyFilter;
import com.datamine.common.security.JwtClaims;
import com.datamine.common.security.MetricsTokenFilter;
import com.datamine.common.security.PasswordChangeFilter;
import com.datamine.common.security.ProblemSecurityHandlers;
import com.datamine.common.security.RunAsTokenFilter;
import com.datamine.common.web.ProblemWriter;
import com.datamine.keys.MetricsToken;

import org.springframework.beans.factory.annotation.Value;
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
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;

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

    private static final String[] ALWAYS_PUBLIC = {
        "/actuator/health",
        "/actuator/health/**",
        "/actuator/info",
        "/v3/api-docs/**",
        "/swagger-ui/**",
        "/swagger-ui.html",
        "/error",
        // scripts/backup.sh asks each service for a copy of its H2 database: the internal key filter checks it
        "/internal/backup",
        // Prometheus, with the metrics token, which the metrics token filter checks
        MetricsToken.PATH
    };

    /** Paths whose Authorization header is not a sign-in token: the metrics token goes there. */
    private static final String[] OTHER_TOKENS = {MetricsToken.PATH};

    @Bean
    @ConditionalOnMissingBean
    public ProblemWriter problemWriter(ObjectMapper objectMapper) {
        return new ProblemWriter(objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public JwtDecoder jwtDecoder(DatamineProperties properties) {
        DatamineProperties.Security security = properties.getSecurity();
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
            ProblemWriter problemWriter,
            @Value("${" + MetricsToken.PROPERTY + ":}") String metricsToken)
            throws Exception {
        DatamineProperties.Security security = properties.getSecurity();
        ProblemSecurityHandlers handlers = new ProblemSecurityHandlers(problemWriter);
        String[] publicPaths = security.getPublicPaths().toArray(String[]::new);
        MetricsToken metrics = MetricsToken.of(metricsToken);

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
                .oauth2ResourceServer(oauth -> oauth.bearerTokenResolver(tokensOutside(withOtherTokens(publicPaths)))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint(handlers)
                        .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))
                .addFilterBefore(
                        new InternalKeyFilter(security.getInternalKey(), problemWriter),
                        BearerTokenAuthenticationFilter.class)
                .addFilterBefore(new MetricsTokenFilter(metrics, problemWriter), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new RunAsTokenFilter(problemWriter), BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new PasswordChangeFilter(problemWriter), RunAsTokenFilter.class);
        return http.build();
    }

    private static String[] withOtherTokens(String[] publicPaths) {
        String[] all = Arrays.copyOf(publicPaths, publicPaths.length + OTHER_TOKENS.length);
        System.arraycopy(OTHER_TOKENS, 0, all, publicPaths.length, OTHER_TOKENS.length);
        return all;
    }

    /**
     * Bearer tokens, except on the public paths: there a token is not looked at, so an expired one sent along does
     * not stand in the way of signing in or renewing.
     */
    private static BearerTokenResolver tokensOutside(String[] publicPaths) {
        DefaultBearerTokenResolver bearer = new DefaultBearerTokenResolver();
        if (publicPaths.length == 0) return bearer;
        RequestMatcher open = new OrRequestMatcher(Arrays.stream(publicPaths)
                .map(path -> (RequestMatcher)
                        PathPatternRequestMatcher.withDefaults().matcher(path))
                .toList());
        return request -> open.matches(request) ? null : bearer.resolve(request);
    }
}
