package com.datamine.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.auth.repository.AuditEventRepository;
import com.datamine.auth.repository.UserSessionRepository;
import com.datamine.auth.service.SessionService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sign-in sessions over real HTTP: the refresh cookie, renewal and its rotation, a refresh token used twice, signing
 * out, the sessions list, what the gateway asks, and the changes that end sessions or make their tokens too old.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:session-test;DB_CLOSE_DELAY=-1",
            "datamine.auth.session-purge-interval=1h",
            "datamine.auth.admin-password=" + AuthApiTest.ADMIN_PASSWORD
        })
class SessionApiTest {

    private static final String ADMIN_PASSWORD = AuthApiTest.ADMIN_PASSWORD;

    private static final String INTERNAL_KEY = "test-only-internal-key-for-tests";
    private static final String COOKIE = "datamine_session";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    /** An answer: status, body, and the refresh cookie it set (null: none; "": removed). */
    record Response(int status, JsonNode body, String cookie, List<String> setCookies, String cacheControl) {}

    /** A signed-in client: its access token and its refresh cookie. */
    record Session(String token, String cookie) {}

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    MovableClock clock;

    @Autowired
    UserSessionRepository sessionRows;

    @Autowired
    SessionService sessionService;

    @Autowired
    AuditEventRepository auditEvents;

    RestClient http;
    Session admin;

    @BeforeEach
    void setUp() {
        // the JDK's client keeps no cookies: each request carries only the cookie the test gives it
        http = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port)
                .build();
        admin = signIn("admin", ADMIN_PASSWORD, "JUnit admin");
    }

    @Test
    void signingInSetsAPrivateCookieAndGivesAShortToken() {
        Response r =
                call(HttpMethod.POST, "/api/auth/login", credentials("admin", ADMIN_PASSWORD), null, null, "Firefox");

        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("expiresIn").asLong()).isEqualTo(900);
        assertThat(r.cacheControl()).isEqualTo("no-store");
        String setCookie = r.setCookies().getFirst();
        assertThat(setCookie)
                .startsWith(COOKIE + "=")
                .contains("Path=/api/auth", "HttpOnly", "SameSite=Strict", "Max-Age=28800")
                .doesNotContain("Secure"); // plain HTTP here
        JsonNode claims = claims(r.body().get("accessToken").asString());
        assertThat(claims.get("ver").asInt()).isZero();
        String sid = claims.get("sid").asString();
        assertThat(r.cookie()).startsWith(sid + ".1.");
        assertThat(sessionRows.findById(sid)).hasValueSatisfying(s -> {
            assertThat(s.getUserAgent()).isEqualTo("Firefox");
            assertThat(s.getAddress()).isEqualTo("127.0.0.1");
        });
    }

    @Test
    void aRenewalGivesANewTokenAndTheNextRefreshToken() {
        Response renewed = refresh(admin.cookie());

        assertThat(renewed.status()).isEqualTo(200);
        String token = renewed.body().get("accessToken").asString();
        assertThat(token).isNotEqualTo(admin.token());
        assertThat(claims(token).get("sid").asString()).isEqualTo(sidOf(admin));
        assertThat(renewed.body().get("user").get("username").asString()).isEqualTo("admin");
        assertThat(renewed.cookie()).startsWith(sidOf(admin) + ".2.");
        assertThat(call(HttpMethod.GET, "/api/auth/me", null, token, null, null).status())
                .isEqualTo(200);
    }

    @Test
    void theRefreshTokenBeforeStillWorksForAFewSecondsAndGetsTheSameAnswer() {
        Response first = refresh(admin.cookie());
        // a second tab, or a reply that was lost: the replaced token comes again at once
        Response again = refresh(admin.cookie());

        assertThat(again.status()).isEqualTo(200);
        assertThat(again.cookie()).isEqualTo(first.cookie());
        assertThat(refresh(again.cookie()).status()).isEqualTo(200); // and the session goes on
    }

    @Test
    void aRefreshTokenUsedAgainLaterEndsTheSession() {
        Response first = refresh(admin.cookie());
        clock.moveBy(Duration.ofSeconds(31));

        Response stolen = refresh(admin.cookie());

        assertThat(stolen.status()).isEqualTo(401);
        assertThat(stolen.body().get("detail").asString()).contains("used twice");
        assertThat(stolen.cookie()).isEmpty();
        assertThat(sessionRows.findById(sidOf(admin))).isEmpty();
        assertThat(refresh(first.cookie()).status()).isEqualTo(401); // the newer one ended with it
        assertThat(audited("SESSION_REUSE", "admin")).isTrue();
    }

    @Test
    void aRefreshNeedsAValidCookie() {
        assertThat(refresh(null).status()).isEqualTo(401);
        assertThat(refresh("nonsense").status()).isEqualTo(401);
        String forged = admin.cookie().substring(0, admin.cookie().length() - 2) + "xx";
        assertThat(refresh(forged).status()).isEqualTo(401);
        String otherSession = UUID.randomUUID() + ".1."
                + admin.cookie().substring(admin.cookie().lastIndexOf('.') + 1);
        assertThat(refresh(otherSession).status()).isEqualTo(401);
        // none of these touched the real session
        assertThat(refresh(admin.cookie()).status()).isEqualTo(200);
    }

    @Test
    void anOldTokenSentAlongDoesNotStandInTheWayOfSigningInOrRenewing() {
        String old = "expired.or.broken";
        Response renewed = call(HttpMethod.POST, "/api/auth/refresh", null, old, admin.cookie(), null);
        assertThat(renewed.status()).isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/auth/login", credentials("admin", ADMIN_PASSWORD), old, null, null)
                        .status())
                .isEqualTo(200);
        assertThat(call(HttpMethod.POST, "/api/auth/logout", null, old, renewed.cookie(), null)
                        .status())
                .isEqualTo(204);
        // anywhere else it is refused
        assertThat(call(HttpMethod.GET, "/api/auth/me", null, old, null, null).status())
                .isEqualTo(401);
    }

    @Test
    void signingOutEndsTheSessionAndRemovesTheCookie() {
        Response out = call(HttpMethod.POST, "/api/auth/logout", null, null, admin.cookie(), null);

        assertThat(out.status()).isEqualTo(204);
        assertThat(out.cookie()).isEmpty();
        assertThat(out.setCookies().getFirst()).contains("Max-Age=0");
        assertThat(refresh(admin.cookie()).status()).isEqualTo(401);
        assertThat(status(sidOf(admin)).status()).isEqualTo(404);
        assertThat(audited("LOGOUT", "admin")).isTrue();
        // signing out without a session is harmless
        assertThat(call(HttpMethod.POST, "/api/auth/logout", null, null, null, null)
                        .status())
                .isEqualTo(204);
    }

    @Test
    void theSessionsListShowsWhereSomeoneIsSignedInAndEndsThem() {
        String name = uniqueName("ines");
        createUser(name, "Engineer@123", roleId("DATA_ENGINEER"));
        String password = chooseOwnPassword(name, "Engineer@123");
        Session laptop = signIn(name, password, "Laptop browser");
        Session phone = signIn(name, password, "Phone browser");
        Session tablet = signIn(name, password, "Tablet browser");

        JsonNode list = call(HttpMethod.GET, "/api/auth/sessions", null, laptop.token(), null, null)
                .body();
        assertThat(list.size()).isEqualTo(3);
        JsonNode current = find(list, sidOf(laptop));
        assertThat(current.get("current").asBoolean()).isTrue();
        assertThat(current.get("userAgent").asString()).isEqualTo("Laptop browser");
        assertThat(current.get("address").asString()).isEqualTo("127.0.0.1");
        assertThat(find(list, sidOf(phone)).get("current").asBoolean()).isFalse();

        // one other session, then the rest but this one
        assertThat(call(HttpMethod.DELETE, "/api/auth/sessions/" + sidOf(phone), null, laptop.token(), null, null)
                        .status())
                .isEqualTo(204);
        assertThat(refresh(phone.cookie()).status()).isEqualTo(401);
        Response others = call(HttpMethod.DELETE, "/api/auth/sessions", null, laptop.token(), null, null);
        assertThat(others.body().get("ended").asInt()).isEqualTo(1);
        assertThat(refresh(tablet.cookie()).status()).isEqualTo(401);
        assertThat(call(HttpMethod.GET, "/api/auth/sessions", null, laptop.token(), null, null)
                        .body()
                        .size())
                .isEqualTo(1);

        // nobody ends someone else's session this way
        assertThat(call(HttpMethod.DELETE, "/api/auth/sessions/" + sidOf(admin), null, laptop.token(), null, null)
                        .status())
                .isEqualTo(404);
        assertThat(refresh(admin.cookie()).status()).isEqualTo(200);
    }

    @Test
    void theGatewayAsksWhetherASessionIsOnWithTheInternalKey() {
        assertThat(call(HttpMethod.GET, "/internal/auth/sessions/" + sidOf(admin), null, null, null, null)
                        .status())
                .isIn(401, 403);

        Response on = status(sidOf(admin));
        assertThat(on.status()).isEqualTo(200);
        assertThat(on.body().get("sessionId").asString()).isEqualTo(sidOf(admin));
        assertThat(on.body().get("tokenVersion").asInt()).isZero();
        assertThat(status(UUID.randomUUID().toString()).status()).isEqualTo(404);
    }

    @Test
    void changesThatTokensMustNotOutliveRaiseTheVersionOrEndTheSessions() {
        String name = uniqueName("omar");
        long id = createUser(name, "Operator@123", roleId("OPERATOR")).get("id").asLong();
        Session user = signIn(name, "Operator@123", "Browser");
        assertThat(version(user)).isZero();

        // another role: the session goes on, but its tokens need the new version (and get the new permissions)
        update(id, name, List.of(roleId("DATA_ENGINEER")), true);
        assertThat(version(user)).isEqualTo(1);
        Response renewed = refresh(user.cookie());
        assertThat(claims(renewed.body().get("accessToken").asString())
                        .get("ver")
                        .asInt())
                .isEqualTo(1);
        assertThat(texts(claims(renewed.body().get("accessToken").asString()).get("perms")))
                .contains("SCHEMA_SYNC");
        user = new Session(renewed.body().get("accessToken").asString(), renewed.cookie());

        // a role's permissions change: the same for everyone who has it
        long roleId = createRole(uniqueName("REPORTS"), List.of("DASHBOARD_VIEW"));
        update(id, name, List.of(roleId("DATA_ENGINEER"), roleId), true);
        int before = version(user);
        call(
                HttpMethod.PUT,
                "/api/roles/" + roleId,
                Map.of("name", roleName(roleId), "permissions", List.of("DASHBOARD_VIEW", "AUDIT_READ")),
                admin.token(),
                null,
                null);
        assertThat(version(user)).isEqualTo(before + 1);

        // disabled: every session ends, and nothing renews
        update(id, name, List.of(roleId("DATA_ENGINEER")), false);
        assertThat(status(sidOf(user)).status()).isEqualTo(404);
        assertThat(refresh(user.cookie()).status()).isEqualTo(401);
        update(id, name, List.of(roleId("DATA_ENGINEER")), true);

        // a password an administrator sets
        user = signIn(name, "Operator@123", "Browser");
        call(
                HttpMethod.POST,
                "/api/users/" + id + "/reset-password",
                Map.of("newPassword", "Reset@1234"),
                admin.token(),
                null,
                null);
        assertThat(refresh(user.cookie()).status()).isEqualTo(401);

        // their own new password: the other sessions end, this one stays and renews to the new version
        Session here = signIn(name, "Reset@1234", "Here");
        Session there = signIn(name, "Reset@1234", "There");
        assertThat(call(
                                HttpMethod.POST,
                                "/api/auth/change-password",
                                Map.of("currentPassword", "Reset@1234", "newPassword", "Mine@12345"),
                                here.token(),
                                null,
                                null)
                        .status())
                .isEqualTo(204);
        assertThat(refresh(there.cookie()).status()).isEqualTo(401);
        Response stays = refresh(here.cookie());
        assertThat(stays.status()).isEqualTo(200);
        assertThat(claims(stays.body().get("accessToken").asString()).get("ver").asInt())
                .isEqualTo(version(here));

        // an administrator signs them out everywhere
        Session again = signIn(name, "Mine@12345", "Again");
        Response ended = call(HttpMethod.DELETE, "/api/users/" + id + "/sessions", null, admin.token(), null, null);
        assertThat(ended.body().get("ended").asInt()).isEqualTo(2);
        assertThat(refresh(again.cookie()).status()).isEqualTo(401);
        assertThat(audited("USER_SESSIONS_END", name)).isTrue();

        // and a deleted user's sessions go with them
        Session last = signIn(name, "Mine@12345", "Last");
        call(HttpMethod.DELETE, "/api/users/" + id, null, admin.token(), null, null);
        assertThat(sessionRows.findById(sidOf(last))).isEmpty();
    }

    @Test
    void theUsersListCountsTheSessionsThatAreOn() {
        String name = uniqueName("lena");
        long id = createUser(name, "Viewer@1234", roleId("VIEWER")).get("id").asLong();
        signIn(name, "Viewer@1234", "One");
        signIn(name, "Viewer@1234", "Two");

        JsonNode user = call(HttpMethod.GET, "/api/users/" + id, null, admin.token(), null, null)
                .body();
        assertThat(user.get("activeSessions").asLong()).isEqualTo(2);
    }

    @Test
    void sessionsEndWhenNothingRenewsThemAndAtTheirMaximumAge() {
        Session idle = signIn("admin", ADMIN_PASSWORD, "Idle");
        Session busy = signIn("admin", ADMIN_PASSWORD, "Busy");

        // renewed every few hours, the busy one goes on; the idle one ends 8 hours after it was last used
        clock.moveBy(Duration.ofHours(6));
        String cookie = renew(busy.cookie()); // 6 h
        clock.moveBy(Duration.ofHours(2).plusMinutes(1)); // 8 h 01
        assertThat(refresh(idle.cookie()).status()).isEqualTo(401);
        assertThat(status(sidOf(idle)).status()).isEqualTo(404);
        cookie = renew(cookie);
        clock.moveBy(Duration.ofHours(6));
        cookie = renew(cookie); // 14 h 01
        clock.moveBy(Duration.ofHours(6));
        cookie = renew(cookie); // 20 h 01
        clock.moveBy(Duration.ofHours(3).plusMinutes(49)); // 23 h 50

        // ten minutes before the 24-hour limit: the token and the cookie end with the session, not later
        Response last = refresh(cookie);
        assertThat(last.status()).isEqualTo(200);
        assertThat(last.body().get("expiresIn").asLong()).isBetween(570L, 600L);
        assertThat(last.setCookies().getFirst()).containsPattern("Max-Age=(5[7-9]\\d|600);");
        clock.moveBy(Duration.ofMinutes(11)); // 24 h 01
        assertThat(refresh(last.cookie()).status()).isEqualTo(401);
    }

    @Test
    void thePurgeDeletesSessionsThatEndedByAge() {
        Session old = signIn("admin", ADMIN_PASSWORD, "Old");
        clock.moveBy(Duration.ofHours(9));
        Session fresh = signIn("admin", ADMIN_PASSWORD, "Fresh");

        sessionService.purge();

        assertThat(sessionRows.findById(sidOf(old))).isEmpty();
        assertThat(sessionRows.findById(sidOf(fresh))).isPresent();
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private Session signIn(String username, String password, String userAgent) {
        Response r = call(HttpMethod.POST, "/api/auth/login", credentials(username, password), null, null, userAgent);
        assertThat(r.status()).as("sign in %s: %s", username, r.body()).isEqualTo(200);
        return new Session(r.body().get("accessToken").asString(), r.cookie());
    }

    /**
     * A user an administrator made signs in, chooses their own password and signs out again, as on their first day.
     * Returns that password.
     */
    private String chooseOwnPassword(String username, String given) {
        Session first = signIn(username, given, "First day");
        String own = given + "-own";
        Response changed = call(
                HttpMethod.POST,
                "/api/auth/change-password",
                Map.of("currentPassword", given, "newPassword", own),
                first.token(),
                null,
                null);
        assertThat(changed.status()).as("change password: %s", changed.body()).isEqualTo(204);
        assertThat(call(HttpMethod.POST, "/api/auth/logout", null, null, first.cookie(), null)
                        .status())
                .isEqualTo(204);
        return own;
    }

    private Response refresh(String cookie) {
        return call(HttpMethod.POST, "/api/auth/refresh", null, null, cookie, null);
    }

    /** Renews and returns the next refresh token. */
    private String renew(String cookie) {
        Response r = refresh(cookie);
        assertThat(r.status()).as("renewal: %s", r.body()).isEqualTo(200);
        return r.cookie();
    }

    private Response status(String sid) {
        return http.get()
                .uri("/internal/auth/sessions/" + sid)
                .header("X-Internal-Key", INTERNAL_KEY)
                .exchange((req, res) -> {
                    byte[] bytes = res.getBody().readAllBytes();
                    return new Response(
                            res.getStatusCode().value(),
                            bytes.length == 0 ? null : JSON.readTree(bytes),
                            null,
                            List.of(),
                            null);
                });
    }

    private int version(Session s) {
        Response r = status(sidOf(s));
        assertThat(r.status()).as("status of %s", sidOf(s)).isEqualTo(200);
        return r.body().get("tokenVersion").asInt();
    }

    private void update(long id, String name, List<Long> roleIds, boolean enabled) {
        Response r = call(
                HttpMethod.PUT,
                "/api/users/" + id,
                Map.of("fullName", "Test " + name, "roleIds", roleIds, "enabled", enabled),
                admin.token(),
                null,
                null);
        assertThat(r.status()).as("update user: %s", r.body()).isEqualTo(200);
    }

    private JsonNode createUser(String username, String password, long roleId) {
        Response r = call(
                HttpMethod.POST,
                "/api/users",
                Map.of(
                        "username",
                        username,
                        "fullName",
                        "Test " + username,
                        "password",
                        password,
                        "roleIds",
                        List.of(roleId),
                        "enabled",
                        true),
                admin.token(),
                null,
                null);
        assertThat(r.status()).as("create user: %s", r.body()).isEqualTo(201);
        return r.body();
    }

    private long createRole(String name, List<String> permissions) {
        Response r = call(
                HttpMethod.POST,
                "/api/roles",
                Map.of("name", name, "permissions", permissions),
                admin.token(),
                null,
                null);
        assertThat(r.status()).as("create role: %s", r.body()).isEqualTo(201);
        return r.body().get("id").asLong();
    }

    private String roleName(long id) {
        return call(HttpMethod.GET, "/api/roles/" + id, null, admin.token(), null, null)
                .body()
                .get("name")
                .asString();
    }

    private long roleId(String name) {
        JsonNode roles = call(HttpMethod.GET, "/api/roles", null, admin.token(), null, null)
                .body();
        for (int i = 0; i < roles.size(); i++) {
            if (roles.get(i).get("name").asString().equals(name))
                return roles.get(i).get("id").asLong();
        }
        throw new AssertionError("No role " + name);
    }

    private boolean audited(String action, String target) {
        return auditEvents.findAll().stream()
                .anyMatch(e -> e.getAction().equals(action) && target.equals(e.getTarget()));
    }

    private static JsonNode find(JsonNode list, String sid) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).get("id").asString().equals(sid)) return list.get(i);
        }
        throw new AssertionError("No session " + sid + " in " + list);
    }

    private static String sidOf(Session s) {
        return claims(s.token()).get("sid").asString();
    }

    private static JsonNode claims(String token) {
        String payload = token.split("\\.")[1];
        return JSON.readTree(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8));
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) values.add(array.get(i).asString());
        return values;
    }

    private static Map<String, Object> credentials(String username, String password) {
        return Map.of("username", username, "password", password);
    }

    private static String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    private Response call(HttpMethod method, String path, Object body, String token, String cookie, String userAgent) {
        RestClient.RequestBodySpec spec = http.method(method).uri(path);
        if (token != null) spec.header("Authorization", "Bearer " + token);
        if (cookie != null) spec.header("Cookie", COOKIE + "=" + cookie);
        if (userAgent != null) spec.header("User-Agent", userAgent);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        return spec.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            List<String> setCookies = res.getHeaders().getOrEmpty("Set-Cookie");
            String value = setCookies.stream()
                    .filter(c -> c.startsWith(COOKIE + "="))
                    .map(c -> c.substring(COOKIE.length() + 1, c.indexOf(';')))
                    .findFirst()
                    .orElse(null);
            return new Response(
                    res.getStatusCode().value(),
                    bytes.length == 0 ? null : readTree(bytes),
                    value,
                    setCookies,
                    res.getHeaders().getCacheControl());
        });
    }

    private static JsonNode readTree(byte[] bytes) throws IOException {
        return JSON.readTree(bytes);
    }
}
