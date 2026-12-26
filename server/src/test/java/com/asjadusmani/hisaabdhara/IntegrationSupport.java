package com.asjadusmani.hisaabdhara;

import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.shared.Vault;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.*;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "hd.sandbox=true",
      "hd.reminders.delay=3600000",
      "hd.reminders.plan=-",
      "hd.origin=http://localhost:3000",
      "hd.inbox=target/test-mail",
      "spring.datasource.hikari.maximum-pool-size=2",
      "logging.structured.format.console="
    })
abstract class IntegrationSupport {
  @Autowired ObjectMapper json;
  @Autowired DataSource db;
  @LocalServerPort int port;
  static final UUID ZERO = new UUID(0, 0);

  // Every scenario starts on the same loopback address. Keep the real per-IP limit
  // within each test and isolate only this test context's registration counter.
  @BeforeEach
  void isolateRegistrations(
      @Autowired StringRedisTemplate redis, @Autowired Vault vault, @Autowired Clock clock) {
    var minute = clock.instant().getEpochSecond() / 60;
    for (String address : List.of("127.0.0.1", "0:0:0:0:0:0:0:1", "::1")) {
      redis.delete("rate:register-ip:" + vault.digest(address) + ":" + minute);
    }
  }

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
    String statement;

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
      return sendAtVersion(method, path, body, key, expected, 0);
    }

    JsonNode sendAtVersion(
        String method, String path, Object body, UUID key, int expected, int version)
        throws Exception {
      var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path));
      if (key != null) req.header("Idempotency-Key", key.toString());
      if (csrf != null) req.header("X-CSRF-Token", csrf);
      if (statement != null) req.header("X-Statement", statement);
      if (method.equals("PATCH") || path.endsWith("/archive") || path.endsWith("/restore"))
        req.header("If-Match", "\"" + version + "\"");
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
}
