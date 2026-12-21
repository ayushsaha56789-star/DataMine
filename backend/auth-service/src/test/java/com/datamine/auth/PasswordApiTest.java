package com.datamine.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Passwords someone else chose must be replaced before anything else works, recent passwords cannot come back, and
 * wrong passwords slow down signing in as that name from that address only, never for everyone.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:password-test;DB_CLOSE_DELAY=-1",
            "datamine.auth.admin-password=" + AuthApiTest.ADMIN_PASSWORD,
            "datamine.auth.sign-in-wait-max=4s"
        })
class PasswordApiTest {

    static final String CHOOSE_FIRST =
            "Choose a new password first: until then, your sign-in works only for changing the password.";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    /** An answer: status, body, Retry-After, and the session cookie it set. */
    record Response(int status, JsonNode body, String retryAfter, String cookie) {}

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
    JdbcTemplate jdbc;

    @Autowired
    PasswordEncoder passwordEncoder;

    RestClient http;
    String admin;

    @BeforeEach
    void setUp() {
        // the JDK's client: Apache HttpClient 5, which RestClient would pick here, sends a request again by itself
        // after a 429 once Retry-After has passed, which would hide every wait this test looks for
        http = RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory())
                .baseUrl("http://localhost:" + port)
                .build();
        admin = token(signIn("admin", AuthApiTest.ADMIN_PASSWORD, null));
    }

    @Test
    void aPasswordSomeoneElseChoseWorksOnlyForChangingIt() {
        String name = uniqueName("nina");
        createUser(name, "Given1234");

        Response first = signIn(name, "Given1234", null);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.body().get("user").get("mustChangePassword").asBoolean())
                .isTrue();
        String token = token(first);
        assertThat(claims(token).get("chpw").asBoolean()).isTrue();

        // who they are: yes; anything else: their own profile, their sessions, what they may not do anyway
        Response me = call(HttpMethod.GET, "/api/auth/me", null, token, null, null);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("mustChangePassword").asBoolean()).isTrue();
        for (Response refused : List.of(
                call(HttpMethod.PUT, "/api/auth/me", Map.of("fullName", "Nina"), token, null, null),
                call(HttpMethod.GET, "/api/auth/sessions", null, token, null, null),
                call(HttpMethod.GET, "/api/users", null, token, null, null))) {
            assertThat(refused.status()).isEqualTo(403);
            assertThat(refused.body().get("detail").asString()).isEqualTo(CHOOSE_FIRST);
        }

        // not the built-in password, which anyone can look up, nor the one they were given
        Response builtIn = changePassword(token, "Given1234", "Admin@123", null);
        assertThat(builtIn.status()).isEqualTo(400);
        assertThat(builtIn.body().get("errors").get("newPassword").asString())
                .isEqualTo("This is DataMine's built-in password, which everyone can look up. Choose another.");
        Response same = changePassword(token, "Given1234", "Given1234", null);
        assertThat(same.status()).isEqualTo(400);
        assertThat(same.body().get("errors").get("newPassword").asString())
                .isEqualTo("The new password must be different from the current one");

        assertThat(changePassword(token, "Given1234", "Nina-own-1", null).status())
                .isEqualTo(204);
        // the token in hand still says so; the session's next one does not, and works everywhere
        assertThat(call(HttpMethod.GET, "/api/auth/sessions", null, token, null, null)
                        .status())
                .isEqualTo(403);
        Response renewed = call(HttpMethod.POST, "/api/auth/refresh", null, null, first.cookie(), null);
        assertThat(renewed.status()).isEqualTo(200);
        assertThat(renewed.body().get("user").get("mustChangePassword").asBoolean())
                .isFalse();
        assertThat(claims(token(renewed)).has("chpw")).isFalse();
        assertThat(call(HttpMethod.GET, "/api/auth/sessions", null, token(renewed), null, null)
                        .status())
                .isEqualTo(200);

        assertThat(auditDetails("LOGIN", name, "SUCCESS")).containsExactly("Must choose a new password first");
    }

    @Test
    void whoeverStillHasTheBuiltInPasswordMustChangeIt() {
        // as DataMine 1.1 left a first administrator nobody changed: the built-in password, and nothing asks
        String name = uniqueName("legacy");
        long id = createUser(name, "Given1234");
        jdbc.update(
                "update app_user set password_hash = ?, must_change_password = false where id = ?",
                passwordEncoder.encode("Admin@123"),
                id);

        Response r = signIn(name, "Admin@123", null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("user").get("mustChangePassword").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("select must_change_password from app_user where id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    void wrongPasswordsSlowDownThatNameFromThatAddressOnly() {
        String name = uniqueName("tom");
        long id = createUser(name, "Given1234");
        String here = "203.0.113.10";
        String there = "198.51.100.20";

        for (int i = 1; i <= 3; i++) {
            Response wrong = signIn(name, "wrong-" + i, here);
            assertThat(wrong.status()).isEqualTo(401);
            assertThat(wrong.body().get("detail").asString()).isEqualTo("Invalid username or password");
        }
        // the fourth waits a second, the right password too: it is not even checked
        Response waits = signIn(name, "Given1234", here);
        assertThat(waits.status()).isEqualTo(429);
        assertThat(waits.retryAfter()).isEqualTo("1");
        assertThat(waits.body().get("retryAfterSeconds").asInt()).isEqualTo(1);
        assertThat(waits.body().get("detail").asString())
                .isEqualTo("Too many wrong passwords. Wait 1 second before trying again.");

        // from elsewhere, the same name signs in as usual
        assertThat(signIn(name, "Given1234", there).status()).isEqualTo(200);
        assertThat(user(id).get("slowedSignIns").asInt()).isEqualTo(1);

        // each wrong password doubles the wait, up to the longest (4 s in this test)
        clock.moveBy(Duration.ofSeconds(1));
        assertThat(signIn(name, "wrong-4", here).status()).isEqualTo(401);
        assertThat(signIn(name, "wrong-5", here).retryAfter()).isEqualTo("2");
        clock.moveBy(Duration.ofSeconds(2));
        assertThat(signIn(name, "wrong-5", here).status()).isEqualTo(401);
        assertThat(signIn(name, "wrong-6", here).retryAfter()).isEqualTo("4");
        clock.moveBy(Duration.ofSeconds(4));
        assertThat(signIn(name, "wrong-6", here).status()).isEqualTo(401);
        assertThat(signIn(name, "wrong-7", here).retryAfter()).isEqualTo("4");

        // each wrong password is in the audit trail with the count and the wait; an attempt that had to wait is not
        List<String> failures = auditDetails("LOGIN", name, "FAILURE");
        assertThat(failures).hasSize(6);
        assertThat(failures.getFirst())
                .isEqualTo("Wrong password; 6 in a row from this address; the next attempt waits 4 seconds");
        assertThat(failures.getLast()).isEqualTo("Wrong password");

        // the right password after the wait: the count starts again
        clock.moveBy(Duration.ofSeconds(4));
        assertThat(signIn(name, "Given1234", here).status()).isEqualTo(200);
        assertThat(user(id).get("slowedSignIns").asInt()).isZero();
        for (int i = 1; i <= 3; i++) {
            assertThat(signIn(name, "wrong-again", here).status()).isEqualTo(401);
        }
        assertThat(signIn(name, "wrong-again", here).status()).isEqualTo(429);
    }

    @Test
    void aNameNoAccountHasWaitsTheSameWay() {
        String nobody = uniqueName("nobody");
        String from = "203.0.113.30";
        for (int i = 1; i <= 3; i++) {
            assertThat(signIn(nobody, "Guess1234", from).status()).isEqualTo(401);
        }
        assertThat(signIn(nobody, "Guess1234", from).status()).isEqualTo(429);
        assertThat(auditDetails("LOGIN", nobody, "FAILURE").getFirst())
                .isEqualTo("Unknown user; 3 in a row from this address; the next attempt waits 1 second");
    }

    @Test
    void attemptsSentAtTheSameMomentAreCountedOneByOne() throws Exception {
        String name = uniqueName("rush");
        createUser(name, "Given1234");
        clock.stop();
        try (ExecutorService pool = Executors.newFixedThreadPool(12)) {
            List<Future<Response>> sent = IntStream.range(0, 12)
                    .mapToObj(i -> pool.submit(() -> signIn(name, "guess-" + i, "203.0.113.40")))
                    .toList();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Response> answer : sent) statuses.add(answer.get().status());
            // three free tries, then everyone waits: none of the others got its password checked
            assertThat(statuses.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting())))
                    .containsOnly(Map.entry(401, 3L), Map.entry(429, 9L));
        } finally {
            clock.restart();
        }
    }

    @Test
    void wrongCurrentPasswordsCountLikeWrongSignIns() {
        String name = uniqueName("eve");
        createUser(name, "Given1234");
        String from = "203.0.113.60";
        String token = token(signIn(name, "Given1234", from));
        for (int i = 1; i <= 3; i++) {
            Response wrong = changePassword(token, "guess-" + i, "Eve-own-1", from);
            assertThat(wrong.status()).isEqualTo(400);
            assertThat(wrong.body().get("errors").get("currentPassword").asString())
                    .isEqualTo("Your current password is not this one");
        }
        assertThat(changePassword(token, "Given1234", "Eve-own-1", from).status())
                .isEqualTo(429);
        assertThat(signIn(name, "Given1234", from).status()).isEqualTo(429);
        assertThat(auditDetails("PASSWORD_CHANGE", name, "FAILURE").getFirst())
                .isEqualTo("Current password was wrong; 3 in a row from this address; the next attempt waits 1 second");
    }

    @Test
    void theLastFivePasswordsCannotBeUsedAgain() {
        String name = uniqueName("hugo");
        createUser(name, "Given1234");
        String token = token(signIn(name, "Given1234", null));
        List<String> mine = List.of("Hugo-own-1", "Hugo-own-2", "Hugo-own-3", "Hugo-own-4", "Hugo-own-5");
        String current = "Given1234";
        for (String next : mine) {
            assertThat(changePassword(token, current, next, null).status()).isEqualTo(204);
            current = next;
        }
        for (String used : mine.subList(0, 4)) {
            Response again = changePassword(token, current, used, null);
            assertThat(again.status()).as(used).isEqualTo(400);
            assertThat(again.body().get("errors").get("newPassword").asString())
                    .isEqualTo("You have used this password recently. Choose one that is not among your last 5.");
        }
        // the one before those five may come back
        assertThat(changePassword(token, current, "Given1234", null).status()).isEqualTo(204);
        assertThat(jdbc.queryForObject(
                        "select count(*) from password_history h join app_user u on u.id = h.user_id"
                                + " where u.username = ?",
                        Integer.class,
                        name))
                .isEqualTo(4);
    }

    @Test
    void anAdministratorsNewPasswordMustBeReplacedAndEndsTheWaits() {
        String name = uniqueName("rita");
        long id = createUser(name, "Given1234");
        String token = token(signIn(name, "Given1234", null));
        assertThat(changePassword(token, "Given1234", "Rita-own-1", null).status())
                .isEqualTo(204);
        String from = "203.0.113.50";
        for (int i = 1; i <= 3; i++) signIn(name, "forgot-" + i, from);
        assertThat(signIn(name, "Rita-own-1", from).status()).isEqualTo(429);
        signIn(name, "forgot-4", "203.0.113.51"); // one wrong password there: no wait yet
        assertThat(listed(name).get("slowedSignIns").asInt()).isEqualTo(1);

        Response reset = call(
                HttpMethod.POST,
                "/api/users/" + id + "/reset-password",
                Map.of("newPassword", "Reset1234"),
                admin,
                null,
                null);
        assertThat(reset.status()).isEqualTo(204);
        JsonNode after = listed(name);
        assertThat(after.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(after.get("slowedSignIns").asInt()).isZero();
        assertThat(audited("action=USER_PASSWORD_RESET&search=" + name).getFirst())
                .isEqualTo("New password set; must choose their own at the next sign-in; signed out of 1 session;"
                        + " sign-in no longer waits at 1 address");

        Response in = signIn(name, "Reset1234", from);
        assertThat(in.status()).isEqualTo(200);
        assertThat(in.body().get("user").get("mustChangePassword").asBoolean()).isTrue();
        // the password they had before is one of their last five
        Response back = changePassword(token(in), "Reset1234", "Rita-own-1", from);
        assertThat(back.status()).isEqualTo(400);
        assertThat(back.body().get("errors").get("newPassword").asString())
                .startsWith("You have used this password recently");
        assertThat(changePassword(token(in), "Reset1234", "Rita-own-2", from).status())
                .isEqualTo(204);
    }

    // ── helpers ──────────────────────────────────────────────────────────

    /** Signs in from this address (X-Forwarded-For, as the gateway sends it), or from the test's own. */
    private Response signIn(String username, String password, String address) {
        return call(
                HttpMethod.POST,
                "/api/auth/login",
                Map.of("username", username, "password", password),
                null,
                null,
                address);
    }

    private Response changePassword(String token, String current, String next, String address) {
        return call(
                HttpMethod.POST,
                "/api/auth/change-password",
                Map.of("currentPassword", current, "newPassword", next),
                token,
                null,
                address);
    }

    private long createUser(String username, String password) {
        long viewer = 0;
        for (JsonNode role :
                call(HttpMethod.GET, "/api/roles", null, admin, null, null).body()) {
            if (role.get("name").asString().equals("VIEWER"))
                viewer = role.get("id").asLong();
        }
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
                        List.of(viewer),
                        "enabled",
                        true),
                admin,
                null,
                null);
        assertThat(r.status()).as("create user: %s", r.body()).isEqualTo(201);
        assertThat(r.body().get("mustChangePassword").asBoolean()).isTrue();
        return r.body().get("id").asLong();
    }

    private JsonNode user(long id) {
        return call(HttpMethod.GET, "/api/users/" + id, null, admin, null, null).body();
    }

    /** The user as the users list shows them. */
    private JsonNode listed(String username) {
        JsonNode page = call(HttpMethod.GET, "/api/users?search=" + username, null, admin, null, null)
                .body();
        assertThat(page.get("content").size()).isEqualTo(1);
        return page.get("content").get(0);
    }

    /** The details of the audit entries of this user (who did it) for this action, the latest first. */
    private List<String> auditDetails(String action, String username, String outcome) {
        return audited("action=" + action + "&outcome=" + outcome + "&username=" + username);
    }

    /** The details of the audit entries this query finds, the latest first. */
    private List<String> audited(String query) {
        JsonNode page = call(HttpMethod.GET, "/api/audit?size=100&" + query, null, admin, null, null)
                .body();
        List<String> details = new ArrayList<>();
        for (JsonNode entry : page.get("content")) {
            details.add(
                    entry.get("details").isNull() ? null : entry.get("details").asString());
        }
        return details;
    }

    private static String token(Response r) {
        assertThat(r.status()).as("sign-in: %s", r.body()).isEqualTo(200);
        return r.body().get("accessToken").asString();
    }

    private static JsonNode claims(String token) {
        return JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
    }

    private static String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Response call(HttpMethod method, String path, Object body, String token, String cookie, String address) {
        RestClient.RequestBodySpec spec = http.method(method).uri(path);
        if (token != null) spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (cookie != null) spec.header(HttpHeaders.COOKIE, "datamine_session=" + cookie);
        if (address != null) spec.header("X-Forwarded-For", address);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        return spec.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            String cookieSet = res.getHeaders().getValuesAsList(HttpHeaders.SET_COOKIE).stream()
                    .filter(c -> c.startsWith("datamine_session="))
                    .map(c -> c.substring("datamine_session=".length(), c.indexOf(';')))
                    .findFirst()
                    .orElse(null);
            return new Response(
                    res.getStatusCode().value(),
                    bytes.length == 0 ? null : readTree(bytes),
                    res.getHeaders().getFirst(HttpHeaders.RETRY_AFTER),
                    cookieSet);
        });
    }

    private static JsonNode readTree(byte[] bytes) throws IOException {
        return JSON.readTree(bytes);
    }
}
