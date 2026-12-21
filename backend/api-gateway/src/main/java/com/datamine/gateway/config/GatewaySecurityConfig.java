package com.datamine.gateway.config;

import com.datamine.gateway.security.SessionCheck;
import com.datamine.gateway.security.SessionCheckingJwtDecoder;

import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * Checks the JWT before a request reaches any service (the services check it again, plus the exact permission), and
 * that its sign-in session is still on (auth-service says, at most every 30 seconds per session). Only signing in,
 * renewing, signing out and the health probes are open; on those a token is not looked at, so an old one never
 * stands in the way.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    /** Paths that need no token: signing in, renewing with the session cookie, and signing out. */
    private static final String[] SIGN_IN_PATHS = {"/api/auth/login", "/api/auth/refresh", "/api/auth/logout"};

    private static final String AUTH_SERVICE = "auth-service";

    @Bean
    public Problems problems(ObjectMapper objectMapper) {
        return new Problems(objectMapper);
    }

    @Bean
    public ReactiveJwtDecoder reactiveJwtDecoder(JwtProperties properties, SessionCheck sessions) {
        String secret = properties.jwtSecret();
        byte[] key = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) {
            throw new IllegalStateException(
                    "datamine.security.jwt-secret (DATAMINE_JWT_SECRET) must be at least 32 bytes");
        }
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // Tokens DataMine's services get for a user (scheduled runs, claim run_as) never work from outside.
        OAuth2TokenValidator<Jwt> noServiceTokens = jwt -> jwt.hasClaim("run_as")
                ? OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "This token is only for DataMine's own services", null))
                : OAuth2TokenValidatorResult.success();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()), noServiceTokens));
        return new SessionCheckingJwtDecoder(decoder, sessions);
    }

    /** Asks auth-service about sessions: found through Eureka, or at datamine.gateway.auth-service-url. */
    @Bean
    public SessionCheck sessionCheck(
            JwtProperties security, GatewayProperties gateway, ObjectProvider<LoadBalancerClientFactory> balancers) {
        HttpClient client = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                .responseTimeout(Duration.ofSeconds(3));
        WebClient http = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(client))
                .build();
        String url = gateway.authServiceUrl();
        Supplier<Mono<URI>> authService;
        if (url != null && !url.isBlank()) {
            URI fixed = URI.create(url.replaceAll("/+$", ""));
            authService = () -> Mono.just(fixed);
        } else {
            authService = () -> Mono.defer(() -> Mono.from(
                            balancers.getObject().getInstance(AUTH_SERVICE).choose()))
                    .filter(Response::hasServer)
                    .map(response -> response.getServer().getUri());
        }
        return new SessionCheck(http, authService, security.internalKey(), gateway.sessionCheck());
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, Problems problems) {
        JwtGrantedAuthoritiesConverter permissions = new JwtGrantedAuthoritiesConverter();
        permissions.setAuthoritiesClaimName("perms");
        permissions.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(permissions);

        ServerAuthenticationEntryPoint entryPoint = (exchange, ex) -> {
            exchange.getResponse().getHeaders().set("WWW-Authenticate", "Bearer");
            return problems.write(
                    exchange,
                    HttpStatus.UNAUTHORIZED,
                    ex instanceof InvalidBearerTokenException
                            ? "Your session has expired or is not valid. Please sign in again."
                            : "Please sign in to continue");
        };
        ServerAccessDeniedHandler deniedHandler = (exchange, ex) ->
                problems.write(exchange, HttpStatus.FORBIDDEN, "You do not have permission to perform this action");

        // An expired token sent along to sign in, renew or sign out is ignored instead of refused
        ServerWebExchangeMatcher signIn = ServerWebExchangeMatchers.pathMatchers(SIGN_IN_PATHS);
        ServerBearerTokenAuthenticationConverter bearer = new ServerBearerTokenAuthenticationConverter();
        ServerAuthenticationConverter tokens = exchange ->
                signIn.matches(exchange).flatMap(match -> match.isMatch() ? Mono.empty() : bearer.convert(exchange));

        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .cors(Customizer.withDefaults())
                .authorizeExchange(ex -> ex.pathMatchers(HttpMethod.OPTIONS)
                        .permitAll()
                        .pathMatchers(SIGN_IN_PATHS)
                        .permitAll()
                        .pathMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .pathMatchers("/api/system/**")
                        .hasAuthority("SYSTEM_MONITOR")
                        .pathMatchers("/api/**")
                        .authenticated()
                        .anyExchange()
                        .denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(
                                new ReactiveJwtAuthenticationConverterAdapter(converter)))
                        .bearerTokenConverter(tokens)
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(deniedHandler))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint).accessDeniedHandler(deniedHandler))
                .build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(GatewayProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.corsAllowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Requested-With"));
        // the session cookie goes with renewing and signing out when the UI is served from another origin
        cors.setAllowCredentials(true);
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
}
