package com.datamine.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.auth.domain.Role;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.service.DataSeeder;
import com.datamine.auth.service.SystemRoles;
import com.datamine.common.security.Permission;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The auth-service REST API over real HTTP, with the real security filter chain and an in-memory database. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "eureka.client.enabled=false",
            "spring.datasource.url=jdbc:h2:mem:auth-test;DB_CLOSE_DELAY=-1",
            "datamine.auth.max-failed-logins=3"
        })
class AuthApiTest {

    private static final String INTERNAL_KEY = "test-only-internal-key-for-tests";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    record Response(int status, JsonNode body, String contentType) {}

    @LocalServerPort
    int port;

    @Autowired
    RoleRepository roles;

    @Autowired
    DataSeeder seeder;

    RestClient http;
    String adminToken;

    @BeforeEach
    void setUp() {
        http = RestClient.create("http://localhost:" + port);
        adminToken = login("admin", "Admin@123");
    }

    @Test
    void loginReturnsTokenAndFullAdminProfile() {
        Response r =
                call(HttpMethod.POST, "/api/auth/login", Map.of("username", "ADMIN ", "password", "Admin@123"), null);
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().get("tokenType").asString()).isEqualTo("Bearer");
        assertThat(r.body().get("expiresIn").asLong()).isEqualTo(28800);
        JsonNode user = r.body().get("user");
        assertThat(user.get("username").asString()).isEqualTo("admin");
        assertThat(texts(user.get("roles"))).containsExactly("ADMIN");
        assertThat(texts(user.get("permissions")))
                .hasSize(14)
                .contains("USER_MANAGE", "SYSTEM_MONITOR", "INTEGRATION_MANAGE", "QUERY_RUN");

        Response me = call(HttpMethod.GET, "/api/auth/me", null, adminToken);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("lastLoginAt").isNull()).isFalse();
    }

    @Test
    void systemRolesOfEarlierInstallsGetNewDefaultPermissionsOnce() {
        Role engineer = roles.findByName("DATA_ENGINEER").orElseThrow();
        assertThat(engineer.getPermissions()).contains(Permission.QUERY_RUN);
        assertThat(engineer.getDefaultsVersion()).isEqualTo(SystemRoles.DEFAULTS_VERSION);
        try {
            // a role as release 1.0.1 left it: no defaults version, no QUERY_RUN
            engineer.getPermissions().remove(Permission.QUERY_RUN);
            engineer.setDefaultsVersion(null);
            roles.save(engineer);
            seeder.run(null);
            Role upgraded = roles.findByName("DATA_ENGINEER").orElseThrow();
            assertThat(upgraded.getPermissions()).contains(Permission.QUERY_RUN, Permission.MIGRATION_RUN);
            assertThat(upgraded.getDefaultsVersion()).isEqualTo(SystemRoles.DEFAULTS_VERSION);

            // an administrator takes it away again: later starts leave it away
            upgraded.getPermissions().remove(Permission.QUERY_RUN);
            roles.save(upgraded);
            seeder.run(null);
            assertThat(roles.findByName("DATA_ENGINEER").orElseThrow().getPermissions())
                    .doesNotContain(Permission.QUERY_RUN)
                    .contains(Permission.MIGRATION_RUN);
            assertThat(roles.findByName("OPERATOR").orElseThrow().getPermissions())
                    .doesNotContain(Permission.QUERY_RUN);
        } finally {
            Role restore = roles.findByName("DATA_ENGINEER").orElseThrow();
            restore.addPermissions(List.of(Permission.QUERY_RUN));
            restore.setDefaultsVersion(SystemRoles.DEFAULTS_VERSION);
            roles.save(restore);
        }
    }

    @Test
    void missingOrBrokenTokenIs401ProblemDetail() {
        Response none = call(HttpMethod.GET, "/api/users", null, null);
        assertThat(none.status()).isEqualTo(401);
        assertThat(none.contentType()).startsWith("application/problem+json");
        assertThat(none.body().get("detail").asString()).isEqualTo("Please sign in to continue");

        String tampered = adminToken.substring(0, adminToken.length() - 4) + "AAAA";
        Response broken = call(HttpMethod.GET, "/api/users", null, tampered);
        assertThat(broken.status()).isEqualTo(401);
        assertThat(broken.body().get("detail").asString()).contains("Please sign in again");
    }

    @Test
    void wrongPasswordsLockTheAccountUntilAnAdminResetsIt() {
        String name = uniqueName("lock");
        long id = createUser(name, "Secret123", roleId("VIEWER")).get("id").asLong();

        assertThat(call(HttpMethod.POST, "/api/auth/login", credentials(name, "wrong-1"), null)
                        .body()
                        .get("detail")
                        .asString())
                .isEqualTo("Invalid username or password");
        call(HttpMethod.POST, "/api/auth/login", credentials(name, "wrong-2"), null);
        Response third = call(HttpMethod.POST, "/api/auth/login", credentials(name, "wrong-3"), null);
        assertThat(third.status()).isEqualTo(401);
        assertThat(third.body().get("detail").asString()).startsWith("Too many failed sign-in attempts");

        Response locked = call(HttpMethod.POST, "/api/auth/login", credentials(name, "Secret123"), null);
        assertThat(locked.status()).isEqualTo(401);
        assertThat(call(HttpMethod.GET, "/api/users/" + id, null, adminToken)
                        .body()
                        .get("locked")
                        .asBoolean())
                .isTrue();

        Response reset = call(
                HttpMethod.POST,
                "/api/users/" + id + "/reset-password",
                Map.of("newPassword", "Fresh1234"),
                adminToken);
        assertThat(reset.status()).isEqualTo(204);
        assertThat(login(name, "Fresh1234")).isNotBlank();

        Response failures =
                call(HttpMethod.GET, "/api/audit?action=LOGIN&outcome=FAILURE&username=" + name, null, adminToken);
        assertThat(failures.body().get("totalElements").asLong()).isGreaterThanOrEqualTo(4);
    }

    @Test
    void permissionsAreEnforced() {
        String name = uniqueName("viewer");
        createUser(name, "Viewer123", roleId("VIEWER"));
        String viewer = login(name, "Viewer123");

        Response users = call(HttpMethod.GET, "/api/users", null, viewer);
        assertThat(users.status()).isEqualTo(403);
        assertThat(users.body().get("detail").asString())
                .isEqualTo("You do not have permission to perform this action");
        assertThat(users.body().get("instance").asString()).isEqualTo("/api/users");
        assertThat(call(HttpMethod.GET, "/api/audit", null, viewer).status()).isEqualTo(403);
        assertThat(call(HttpMethod.GET, "/api/roles", null, viewer).status()).isEqualTo(403);
        assertThat(call(HttpMethod.POST, "/api/roles", roleBody("HACKERS", List.of()), viewer)
                        .status())
                .isEqualTo(403);

        Response stats = call(HttpMethod.GET, "/api/admin/stats", null, viewer);
        assertThat(stats.status()).isEqualTo(200);
        assertThat(stats.body().get("recentActivity").size()).isZero();

        Response adminStats = call(HttpMethod.GET, "/api/admin/stats", null, adminToken);
        assertThat(adminStats.body().get("recentActivity").size()).isPositive();
        assertThat(adminStats.body().get("logins24h").asLong()).isPositive();
    }

    @Test
    void validationErrorsNameTheFields() {
        Response r = call(
                HttpMethod.POST,
                "/api/users",
                Map.of("username", "ok-name", "fullName", "", "email", "not-an-email", "password", "x"),
                adminToken);
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.body().get("type").asString()).isEqualTo("about:blank");
        assertThat(r.body().get("instance").asString()).isEqualTo("/api/users");
        assertThat(r.body().get("errors").has("fullName")).isTrue();
        assertThat(r.body().get("errors").has("email")).isTrue();

        Response weak = call(
                HttpMethod.POST,
                "/api/users",
                Map.of("username", uniqueName("weak"), "fullName", "Weak", "password", "onlyletters"),
                adminToken);
        assertThat(weak.status()).isEqualTo(400);
        assertThat(weak.body().get("detail").asString()).contains("letter and a number");
    }

    @Test
    void userAdministrationRules() {
        String name = uniqueName("maya");
        JsonNode created = createUser(name, "Maya12345", roleId("DATA_ENGINEER"));
        long id = created.get("id").asLong();
        assertThat(created.get("roles").get(0).get("name").asString()).isEqualTo("DATA_ENGINEER");

        Response duplicate = call(
                HttpMethod.POST,
                "/api/users",
                Map.of("username", name, "fullName", "Again", "password", "Maya12345"),
                adminToken);
        assertThat(duplicate.status()).isEqualTo(409);

        Response updated = call(
                HttpMethod.PUT,
                "/api/users/" + id,
                Map.of(
                        "fullName",
                        "Maya R",
                        "email",
                        "maya@corp.io",
                        "roleIds",
                        List.of(roleId("OPERATOR")),
                        "enabled",
                        false),
                adminToken);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("enabled").asBoolean()).isFalse();
        assertThat(call(HttpMethod.POST, "/api/auth/login", credentials(name, "Maya12345"), null)
                        .body()
                        .get("detail")
                        .asString())
                .contains("disabled");

        long adminId = call(HttpMethod.GET, "/api/auth/me", null, adminToken)
                .body()
                .get("id")
                .asLong();
        assertThat(call(HttpMethod.DELETE, "/api/users/" + adminId, null, adminToken)
                        .status())
                .isEqualTo(409);
        Response dropOwnAdmin = call(
                HttpMethod.PUT,
                "/api/users/" + adminId,
                Map.of("fullName", "Platform Admin", "roleIds", List.of(roleId("VIEWER")), "enabled", true),
                adminToken);
        assertThat(dropOwnAdmin.status()).isEqualTo(409);
        assertThat(dropOwnAdmin.body().get("detail").asString()).contains("ADMIN role");

        assertThat(call(HttpMethod.DELETE, "/api/users/" + id, null, adminToken).status())
                .isEqualTo(204);
        assertThat(call(HttpMethod.GET, "/api/users/" + id, null, adminToken).status())
                .isEqualTo(404);
    }

    @Test
    void roleAdministrationRules() {
        Response created = call(
                HttpMethod.POST,
                "/api/roles",
                roleBody(
                        "auditor " + UUID.randomUUID().toString().substring(0, 4),
                        List.of("AUDIT_READ", "DASHBOARD_VIEW")),
                adminToken);
        assertThat(created.status()).isEqualTo(201);
        long id = created.body().get("id").asLong();
        assertThat(created.body().get("name").asString()).startsWith("AUDITOR_");
        assertThat(texts(created.body().get("permissions"))).containsExactly("DASHBOARD_VIEW", "AUDIT_READ");

        Response unknown = call(HttpMethod.POST, "/api/roles", roleBody("BAD_ROLE", List.of("FLY")), adminToken);
        assertThat(unknown.status()).isEqualTo(400);

        long adminRole = roleId("ADMIN");
        assertThat(call(HttpMethod.PUT, "/api/roles/" + adminRole, roleBody("BOSS", List.of()), adminToken)
                        .status())
                .isEqualTo(400);
        Response adminKeepsAll =
                call(HttpMethod.PUT, "/api/roles/" + adminRole, roleBody("ADMIN", List.of()), adminToken);
        assertThat(adminKeepsAll.status()).isEqualTo(200);
        assertThat(adminKeepsAll.body().get("permissions").size()).isEqualTo(14);
        assertThat(call(HttpMethod.DELETE, "/api/roles/" + adminRole, null, adminToken)
                        .status())
                .isEqualTo(409);

        String name = uniqueName("aud");
        long userId = createUser(name, "Audit1234", id).get("id").asLong();
        assertThat(call(HttpMethod.DELETE, "/api/roles/" + id, null, adminToken).status())
                .isEqualTo(409);
        call(HttpMethod.DELETE, "/api/users/" + userId, null, adminToken);
        assertThat(call(HttpMethod.DELETE, "/api/roles/" + id, null, adminToken).status())
                .isEqualTo(204);

        Response permissions = call(HttpMethod.GET, "/api/permissions", null, adminToken);
        assertThat(permissions.body().size()).isEqualTo(14);
        assertThat(permissions.body().get(0).get("group").asString()).isEqualTo("Dashboard");
    }

    @Test
    void profileAndPasswordChange() {
        String name = uniqueName("self");
        createUser(name, "Self12345", roleId("VIEWER"));
        String token = login(name, "Self12345");

        Response updated = call(
                HttpMethod.PUT,
                "/api/auth/me",
                Map.of("fullName", "Self Service", "email", "self@corp.io", "theme", "light", "accent", "lime"),
                token);
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("theme").asString()).isEqualTo("light");
        assertThat(call(HttpMethod.PUT, "/api/auth/me", Map.of("fullName", "X", "theme", "neon"), token)
                        .status())
                .isEqualTo(400);

        Response wrong = call(
                HttpMethod.POST,
                "/api/auth/change-password",
                Map.of("currentPassword", "nope", "newPassword", "Next12345"),
                token);
        assertThat(wrong.status()).isEqualTo(400);
        Response ok = call(
                HttpMethod.POST,
                "/api/auth/change-password",
                Map.of("currentPassword", "Self12345", "newPassword", "Next12345"),
                token);
        assertThat(ok.status()).isEqualTo(204);
        assertThat(login(name, "Next12345")).isNotBlank();
    }

    @Test
    void internalAuditEndpointNeedsTheInternalKey() {
        Map<String, Object> event = Map.of(
                "username",
                "admin",
                "service",
                "migration-service",
                "action",
                "MIGRATION_START",
                "target",
                "Nightly",
                "outcome",
                "SUCCESS");
        Response withoutKey = http.post()
                .uri("/internal/audit")
                .contentType(MediaType.APPLICATION_JSON)
                .body(event)
                .exchange((req, res) -> new Response(res.getStatusCode().value(), null, null));
        assertThat(withoutKey.status()).isEqualTo(403);

        Response withKey = http.post()
                .uri("/internal/audit")
                .header("X-Internal-Key", INTERNAL_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .body(event)
                .exchange((req, res) -> new Response(res.getStatusCode().value(), null, null));
        assertThat(withKey.status()).isEqualTo(202);

        Response found = call(HttpMethod.GET, "/api/audit?action=migration_start&search=nightly", null, adminToken);
        assertThat(found.body().get("totalElements").asLong()).isPositive();
        assertThat(found.body().get("content").get(0).get("service").asString()).isEqualTo("migration-service");
    }

    @Test
    void runAsTokensFollowTheUserAndOnlyWorkInternally() throws IOException {
        String name = uniqueName("owner");
        long id = createUser(name, "Owner1234", roleId("OPERATOR")).get("id").asLong();
        Map<String, Object> ask = Map.of(
                "username",
                name.toUpperCase(),
                "permissions",
                List.of("MIGRATION_RUN", "connection_use"),
                "purpose",
                "schedule of migration 7 (Nightly)");

        assertThat(runAs(ask, null).status()).isEqualTo(403);

        Response granted = runAs(ask, INTERNAL_KEY);
        assertThat(granted.status()).as(String.valueOf(granted.body())).isEqualTo(200);
        assertThat(granted.body().get("expiresIn").asLong()).isEqualTo(60);
        assertThat(granted.body().get("username").asString()).isEqualTo(name);
        assertThat(texts(granted.body().get("permissions"))).containsExactly("CONNECTION_USE", "MIGRATION_RUN");
        String token = granted.body().get("accessToken").asString();
        JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        assertThat(claims.get("sub").asString()).isEqualTo(name);
        assertThat(claims.get("run_as").asString()).isEqualTo("schedule of migration 7 (Nightly)");
        assertThat(texts(claims.get("perms"))).containsExactly("CONNECTION_USE", "MIGRATION_RUN");
        assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(60);

        Response outside = call(HttpMethod.GET, "/api/auth/me", null, token);
        assertThat(outside.status()).isEqualTo(401);
        assertThat(outside.body().get("detail").asString()).contains("only for DataMine's own services");

        Response missing =
                runAs(Map.of("username", name, "permissions", List.of("MIGRATION_RUN", "USER_MANAGE")), INTERNAL_KEY);
        assertThat(missing.status()).isEqualTo(403);
        assertThat(missing.body().get("detail").asString())
                .isEqualTo("The user " + name + " no longer has the permission \"Manage users\"");
        assertThat(runAs(Map.of("username", name, "permissions", List.of("FLY")), INTERNAL_KEY)
                        .status())
                .isEqualTo(400);
        assertThat(runAs(Map.of("permissions", List.of("MIGRATION_RUN")), INTERNAL_KEY)
                        .status())
                .isEqualTo(400);

        call(
                HttpMethod.PUT,
                "/api/users/" + id,
                Map.of("fullName", "Owner", "roleIds", List.of(roleId("OPERATOR")), "enabled", false),
                adminToken);
        Response disabled = runAs(ask, INTERNAL_KEY);
        assertThat(disabled.status()).isEqualTo(409);
        assertThat(disabled.body().get("detail").asString()).isEqualTo("The user " + name + " is disabled");

        assertThat(call(HttpMethod.DELETE, "/api/users/" + id, null, adminToken).status())
                .isEqualTo(204);
        Response gone = runAs(ask, INTERNAL_KEY);
        assertThat(gone.status()).isEqualTo(404);
        assertThat(gone.body().get("detail").asString()).isEqualTo("The user " + name + " no longer exists");

        JsonNode audit = call(HttpMethod.GET, "/api/audit?action=run_as_token&search=" + name, null, adminToken)
                .body();
        // One token given, three refused (requests that are malformed are not audited).
        assertThat(audit.get("totalElements").asLong()).isEqualTo(4);
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private String login(String username, String password) {
        Response r = call(HttpMethod.POST, "/api/auth/login", credentials(username, password), null);
        assertThat(r.status()).as("login %s: %s", username, r.body()).isEqualTo(200);
        return r.body().get("accessToken").asString();
    }

    private Response runAs(Map<String, Object> body, String internalKey) {
        RestClient.RequestBodySpec spec = http.post().uri("/internal/auth/run-as");
        if (internalKey != null) spec.header("X-Internal-Key", internalKey);
        return spec.contentType(MediaType.APPLICATION_JSON).body(body).exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            return new Response(res.getStatusCode().value(), bytes.length == 0 ? null : readTree(bytes), "");
        });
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
                adminToken);
        assertThat(r.status()).as("create user: %s", r.body()).isEqualTo(201);
        return r.body();
    }

    private long roleId(String name) {
        JsonNode roles = call(HttpMethod.GET, "/api/roles", null, adminToken).body();
        for (int i = 0; i < roles.size(); i++) {
            if (roles.get(i).get("name").asString().equals(name))
                return roles.get(i).get("id").asLong();
        }
        throw new AssertionError("No role " + name);
    }

    private static Map<String, Object> credentials(String username, String password) {
        return Map.of("username", username, "password", password);
    }

    private static Map<String, Object> roleBody(String name, List<String> permissions) {
        return Map.of("name", name, "description", "Test role", "color", "#f472b6", "permissions", permissions);
    }

    private static String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) values.add(array.get(i).asString());
        return values;
    }

    private Response call(HttpMethod method, String path, Object body, String token) {
        RestClient.RequestBodySpec spec = http.method(method).uri(path);
        if (token != null) spec.header("Authorization", "Bearer " + token);
        if (body != null) spec.contentType(MediaType.APPLICATION_JSON).body(body);
        return spec.exchange((req, res) -> {
            byte[] bytes = res.getBody().readAllBytes();
            return new Response(
                    res.getStatusCode().value(),
                    bytes.length == 0 ? null : readTree(bytes),
                    res.getHeaders().getContentType() == null
                            ? ""
                            : res.getHeaders().getContentType().toString());
        });
    }

    private static JsonNode readTree(byte[] bytes) throws IOException {
        return JSON.readTree(bytes);
    }
}
