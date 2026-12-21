package com.datamine.gateway.config;

import com.datamine.gateway.security.SessionCheck;
import com.datamine.gateway.security.SessionCheckingJwtDecoder;
import com.datamine.gateway.web.ClientAddress;
import com.datamine.gateway.web.GatewayTraces;
import com.datamine.gateway.web.MetricsTokenWebFilter;
import com.datamine.gateway.web.RateLimitFilter;
import com.datamine.keys.MetricsToken;
import com.datamine.keys.TlsEnvironmentPostProcessor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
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
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.header.CrossOriginResourcePolicyServerHttpHeadersWriter;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLException;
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

    /**
     * Set on a token whose user must choose a new password (datamine-common's JwtClaims.MUST_CHANGE_PASSWORD): it gets
     * no permissions here, and works only for who-am-I and changing the password, as in the services.
     */
    static final String MUST_CHANGE_PASSWORD = "chpw";

    static final String CHOOSE_FIRST =
            "Choose a new password first: until then, your sign-in works only for changing the password.";
    private static final String NO_PERMISSION = "You do not have permission to perform this action";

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

    /** The gateway's own calls to the services: over HTTPS with TLS between the services. */
    @Bean
    public InternalHttp internalHttp(
            ObjectProvider<SslBundles> bundles,
            @Value("${" + TlsEnvironmentPostProcessor.INTERNAL + ":false}") boolean internalTls)
            throws SSLException {
        if (!internalTls) return InternalHttp.plain();
        return InternalHttp.trusting(bundles.getObject()
                .getBundle(TlsEnvironmentPostProcessor.BUNDLE)
                .getManagers()
                .getTrustManagerFactory());
    }

    /** Asks auth-service about sessions: found through Eureka, or at datamine.gateway.auth-service-url. */
    @Bean
    public SessionCheck sessionCheck(
            JwtProperties security,
            GatewayProperties gateway,
            ObjectProvider<LoadBalancerClientFactory> balancers,
            InternalHttp internalHttp) {
        WebClient http = internalHttp.client(Duration.ofSeconds(2), Duration.ofSeconds(3));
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

    /** Decides the browser's address, for the limits here and for the services. */
    @Bean
    public ClientAddress clientAddress(GatewayProperties properties) {
        return new ClientAddress(properties.proxyHops());
    }

    /** How often one client may sign in, and call the rest of the API. */
    @Bean
    public GatewayTraces gatewayTraces() {
        return new GatewayTraces();
    }

    @Bean
    public MetricsTokenWebFilter metricsTokenWebFilter(
            @Value("${" + MetricsToken.PROPERTY + ":}") String token, Problems problems) {
        return new MetricsTokenWebFilter(MetricsToken.of(token), problems);
    }

    @Bean
    public RateLimitFilter rateLimitFilter(GatewayProperties properties, Problems problems) {
        return new RateLimitFilter(properties.signInLimit(), properties.requestLimit(), problems);
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, Problems problems) {
        JwtGrantedAuthoritiesConverter permissions = new JwtGrantedAuthoritiesConverter();
        permissions.setAuthoritiesClaimName("perms");
        permissions.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(
                jwt -> mustChangePassword(jwt) ? List.<GrantedAuthority>of() : permissions.convert(jwt));

        ServerAuthenticationEntryPoint entryPoint = (exchange, ex) -> {
            exchange.getResponse().getHeaders().set("WWW-Authenticate", "Bearer");
            return problems.write(
                    exchange,
                    HttpStatus.UNAUTHORIZED,
                    ex instanceof InvalidBearerTokenException
                            ? "Your session has expired or is not valid. Please sign in again."
                            : "Please sign in to continue");
        };
        ServerAccessDeniedHandler deniedHandler = (exchange, ex) -> exchange.getPrincipal()
                .map(user -> user instanceof JwtAuthenticationToken token && mustChangePassword(token.getToken())
                        ? CHOOSE_FIRST
                        : NO_PERMISSION)
                .defaultIfEmpty(NO_PERMISSION)
                .flatMap(detail -> problems.write(exchange, HttpStatus.FORBIDDEN, detail));

        // An expired token sent along to sign in, renew or sign out is ignored instead of refused, and the metrics
        // token (MetricsTokenWebFilter checks it) is not a sign-in token
        ServerWebExchangeMatcher signIn = ServerWebExchangeMatchers.pathMatchers(withMetrics(SIGN_IN_PATHS));
        ServerBearerTokenAuthenticationConverter bearer = new ServerBearerTokenAuthenticationConverter();
        ServerAuthenticationConverter tokens = exchange ->
                signIn.matches(exchange).flatMap(match -> match.isMatch() ? Mono.empty() : bearer.convert(exchange));

        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                // An API answer is data, never a page: nothing in it may load or run, nor may a page frame it. Besides
                // Spring Security's defaults (nosniff, no-store, X-Frame-Options DENY, Referrer-Policy no-referrer).
                // Strict-Transport-Security comes from the UI's web server, which knows the address the browser used.
                .headers(headers -> headers.contentSecurityPolicy(
                                csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .crossOriginResourcePolicy(corp -> corp.policy(
                                CrossOriginResourcePolicyServerHttpHeadersWriter.CrossOriginResourcePolicy.SAME_ORIGIN))
                        .hsts(ServerHttpSecurity.HeaderSpec.HstsSpec::disable))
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
                        .pathMatchers(MetricsToken.PATH)
                        .permitAll()
                        // all a sign-in that must choose a new password may do (signing out is open)
                        .pathMatchers(HttpMethod.GET, "/api/auth/me")
                        .authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/auth/change-password")
                        .authenticated()
                        .pathMatchers("/api/system/**")
                        .hasAuthority("SYSTEM_MONITOR")
                        .pathMatchers("/api/**")
                        .access(GatewaySecurityConfig::withOwnPassword)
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

    private static String[] withMetrics(String[] paths) {
        String[] all = java.util.Arrays.copyOf(paths, paths.length + 1);
        all[paths.length] = MetricsToken.PATH;
        return all;
    }

    /** Signed in, with a password of their own. */
    private static Mono<AuthorizationResult> withOwnPassword(
            Mono<Authentication> authentication, AuthorizationContext context) {
        return authentication
                .filter(Authentication::isAuthenticated)
                .map(user -> (AuthorizationResult) new AuthorizationDecision(
                        !(user instanceof JwtAuthenticationToken token && mustChangePassword(token.getToken()))))
                .defaultIfEmpty(new AuthorizationDecision(false));
    }

    static boolean mustChangePassword(Jwt jwt) {
        return Boolean.TRUE.equals(jwt.getClaimAsBoolean(MUST_CHANGE_PASSWORD));
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(GatewayProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.corsAllowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Requested-With"));
        // the session cookie goes with renewing and signing out when the UI is served from another origin
        cors.setAllowCredentials(true);
        // an error's reference, for a UI served from another origin
        cors.setExposedHeaders(List.of(GatewayTraces.HEADER));
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
}
