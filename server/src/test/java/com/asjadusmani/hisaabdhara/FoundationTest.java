package com.asjadusmani.hisaabdhara;

import static org.junit.jupiter.api.Assertions.*;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.*;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hd.sandbox=true",
      "hd.origin=http://localhost:3000",
      "hd.inbox=target/test-mail",
      "spring.datasource.hikari.maximum-pool-size=2",
      "logging.structured.format.console="
    })
class FoundationTest {
  @Autowired ObjectMapper json;
  @Autowired DataSource db;
  @LocalServerPort int port;
  static final UUID ZERO = new UUID(0, 0);

  @DynamicPropertySource
  static void provision(DynamicPropertyRegistry props) throws Exception {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    props.add("hd.secret", () -> Base64.getEncoder().encodeToString(bytes));
    if ("true".equals(System.getenv("HD_TEST_EXTERNAL"))) return;
    var pg = new PostgreSQLContainer("postgres:19.0");
    var redis = new GenericContainer<>("redis:8.12.2").withExposedPorts(6379);
    pg.start();
    redis.start();
    String password = UUID.randomUUID().toString();
    try (var conn =
        DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())) {
      conn.createStatement().execute("create role hd_app login password '" + password + "'");
    }
    props.add("spring.datasource.url", pg::getJdbcUrl);
    props.add("spring.datasource.password", () -> password);
    props.add("spring.flyway.user", pg::getUsername);
    props.add("spring.flyway.password", pg::getPassword);
    props.add("spring.data.redis.host", redis::getHost);
    props.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
  }

  class Client {
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    String csrf;

    Client() throws Exception {
      csrf = get("/auth/csrf", 200).get("token").asString();
    }

    JsonNode get(String path, int status) throws Exception {
      return send("GET", path, null, null, status);
    }

    JsonNode post(String path, Object body, int status) throws Exception {
      return send("POST", path, body, UUID.randomUUID(), status);
    }

    JsonNode send(String method, String path, Object body, UUID key, int expected)
        throws Exception {
      var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
      if (key != null) req.header("Idempotency-Key", key.toString());
      if (csrf != null) req.header("X-CSRF-Token", csrf);
      if (method.equals("PATCH")) req.header("If-Match", "\"0\"");
      var payload =
          body == null
              ? HttpRequest.BodyPublishers.noBody()
              : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
      var res =
          http.send(
              req.header("Content-Type", "application/json").method(method, payload).build(),
              HttpResponse.BodyHandlers.ofString());
      assertEquals(expected, res.statusCode(), () -> path + " got " + res.statusCode());
      return res.body().isBlank() ? json.createObjectNode() : json.readTree(res.body());
    }

    JsonNode register() throws Exception {
      var response =
          post(
              "/auth/register",
              Map.of(
                  "email",
                  UUID.randomUUID() + "@example.org",
                  "password",
                  UUID.randomUUID().toString()),
              202);
      var secret =
          Files.readString(Path.of("target/test-mail", response.get("id").asString() + ".txt"));
      return post("/auth/verify-email", Map.of("token", secret), 200);
    }

    String business() throws Exception {
      return post("/businesses", shop, 201).get("id").asString();
    }
  }

  final Map<String, String> shop = Map.of("name", "Asha Stores", "type", "Retail");

  @Test
  void isolatesTenantsOnReadsWritesAndReusedConnections() throws Exception {
    Client a = new Client(), b = new Client();
    a.register();
    b.register();
    String left = a.business(), right = b.business();
    for (int i = 0; i < 3; i++) {
      a.get("/businesses/" + right, 404);
      b.get("/businesses/" + left, 404);
      a.send("PATCH", "/businesses/" + right, shop, UUID.randomUUID(), 404);
      b.get("/businesses/" + left + "/audit", 404);
      assertEquals(left, a.get("/businesses", 200).get("items").get(0).get("id").asString());
      assertEquals(1, b.get("/businesses", 200).get("items").size());
    }
    try (var c = db.getConnection();
        var r =
            c.createStatement()
                .executeQuery(
                    "select current_user,(select count(*) from businesses),(select count(*) from"
                        + " memberships)")) {
      assertTrue(r.next());
      assertEquals("hd_app", r.getString(1));
      assertEquals(0, r.getInt(2));
      assertEquals(0, r.getInt(3));
    }
  }

  @Test
  void commandsAreIdempotentAndUpdatesAreVersioned() throws Exception {
    Client c = new Client();
    c.register();
    UUID key = UUID.randomUUID();
    var first = c.send("POST", "/businesses", shop, key, 201);
    assertEquals(first, c.send("POST", "/businesses", shop, key, 201));
    c.send("POST", "/businesses", Map.of("name", "Different", "type", "Retail"), key, 409);
    String path = "/businesses/" + first.get("id").asString();
    c.send("PATCH", path, shop, UUID.randomUUID(), 200);
    c.send("PATCH", path, shop, UUID.randomUUID(), 412);
    assertEquals(2, c.get(path + "/audit", 200).get("items").size());
  }

  @Test
  void rejectsMissingCsrfAndRevokesDevices() throws Exception {
    Client c = new Client();
    c.get("/me", 401);
    c.register();
    String token = c.csrf;
    c.csrf = null;
    c.post("/businesses", shop, 403);
    c.csrf = token;
    c.post("/auth/refresh", null, 200);
    c.get("/me", 200);
    c.post("/auth/logout-all", null, 204);
    c.get("/me", 401);
    c.post("/auth/refresh", null, 401);
  }

  @Test
  void otpIsSingleUseAndPinLocksServerAccess() throws Exception {
    Client c = new Client();
    var issued =
        c.post(
            "/auth/otp/challenges", Map.of("mobile", "+919000000001", "purpose", "SIGN_UP"), 202);
    String challenge = issued.get("id").asString();
    var code =
        Map.of(
            "challengeId",
            challenge,
            "code",
            Files.readString(Path.of("target/test-mail", challenge + ".txt")));
    c.post("/auth/otp/verify", code, 200);
    c.post("/auth/otp/verify", code, 422);
    var pin = Map.of("pin", "483950");
    c.post("/auth/pin", pin, 204);
    c.post("/auth/lock", null, 204);
    c.get("/businesses", 423);
    c.post("/auth/unlock", Map.of("pin", "132456"), 403);
    c.post("/auth/unlock", pin, 204);
    c.get("/businesses", 200);
  }
}
