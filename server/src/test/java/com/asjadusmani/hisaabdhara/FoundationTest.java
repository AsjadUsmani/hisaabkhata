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

  @Test
  void ownerCanSuspendStaffButStaffCannotChangeBusinessOrListMemberships() throws Exception {
    Client a = new Client(), b = new Client();
    var owner = a.register().get("user").get("id").asString();
    var staff = b.register().get("user").get("id").asString();
    String id = a.business(), path = "/businesses/" + id;
    UUID membership = UUID.randomUUID();
    try (var c = db.getConnection()) {
      c.setAutoCommit(false);
      var bind =
          c.prepareStatement(
              "select set_config('hd.business',?,true),set_config('hd.actor',?,true)");
      bind.setString(1, id);
      bind.setString(2, owner);
      bind.execute();
      var add =
          c.prepareStatement(
              "insert into memberships(id,user_id,business_id,role) values(?,?,?,'STAFF')");
      add.setObject(1, membership);
      add.setObject(2, UUID.fromString(staff));
      add.setObject(3, UUID.fromString(id));
      add.executeUpdate();
      c.commit();
    }
    b.get(path, 200);
    b.get(path + "/audit", 403);
    b.get(path + "/members", 403);
    b.send("PATCH", path, shop, UUID.randomUUID(), 403);
    var prefs = b.get(path + "/preferences", 200);
    b.send("PATCH", path + "/preferences", prefs, UUID.randomUUID(), 200);
    var change = Map.of("role", "STAFF", "status", "SUSPENDED", "grants", List.of());
    a.send("PATCH", path + "/members/" + membership, change, UUID.randomUUID(), 200);
    b.get(path, 404);
    assertTrue(b.get("/businesses", 200).get("items").isEmpty());
  }

  @Test
  void passkeyRegistrationRequiresLoginAndRejectsInvalidResponses() throws Exception {
    Client client = new Client();
    var request = Map.of("purpose", "REGISTER");
    client.post("/auth/passkeys/options", request, 403);
    client.register();
    var challenge =
        client.post("/auth/passkeys/options", request, 200).get("challengeId").asString();
    var response = Map.of("challengeId", challenge, "credential", Map.of("invalid", true));
    client.post("/auth/passkeys/verify", response, 422);
    client.post("/auth/passkeys/verify", response, 422);
  }

  private String addContact(Client c, String root, String kind, Map<String, String> settings)
      throws Exception {
    var profile =
        Map.of(
            "name",
            "Anjali Patel",
            "mobile",
            "+919876543210",
            "notes",
            "Friday delivery",
            "tags",
            List.of("Retail"));
    var terms = new HashMap<>(settings);
    terms.put("kind", kind);
    var contact = c.post(root + "/customers", Map.of("profile", profile, "account", terms), 201);
    return root + "/accounts/" + contact.at("/accounts/0/id").asString();
  }

  private String id(JsonNode posting) {
    return posting.at("/entries/0/id").asString();
  }

  private void balance(JsonNode posting, String amount) {
    assertEquals(amount, posting.at("/balance/signedPaise").asString());
  }

  @Test
  void handCalculatedStatementReplaysReceiptsAndCorrectsWithoutMutatingHistory() throws Exception {
    var c = new Client();
    c.register();
    String root = "/businesses/" + c.business(),
        account = addContact(c, root, "CUSTOMER", Map.of()),
        path = account + "/entries";
    assertEquals(1, c.get(root + "/accounts?q=6543", 200).get("items").size());
    assertEquals(1, c.get(root + "/accounts?q=Anjli", 200).get("items").size());
    assertEquals(1, c.get(root + "/accounts?q=friday", 200).get("items").size());
    var a =
        c.post(
            path,
            Map.of(
                "type",
                "OPENING",
                "openingDirection",
                "DUE",
                "amountPaise",
                "50000",
                "entryDate",
                "2026-12-10",
                "dueDate",
                "2026-12-12"),
            201);
    balance(a, "50000");
    var b =
        c.post(
            path,
            Map.of(
                "type",
                "YOU_GAVE",
                "amountPaise",
                "80000",
                "entryDate",
                "2026-12-11",
                "dueDate",
                "2026-12-20"),
            201);
    balance(b, "130000");
    var key = UUID.randomUUID();
    var receipt =
        Map.of(
            "type",
            "YOU_GOT",
            "amountPaise",
            "90000",
            "entryDate",
            "2026-12-14",
            "paymentMode",
            "CASH");
    var paid = c.send("POST", path, receipt, key, 201);
    balance(paid, "40000");
    assertEquals(id(a), paid.at("/allocations/0/dueEntryId").asString());
    assertEquals("40000", paid.at("/allocations/1/amountPaise").asString());
    assertEquals(paid, c.send("POST", path, receipt, key, 201));
    balance(
        c.post(
            path,
            Map.of("type", "DISCOUNT", "amountPaise", "5000", "entryDate", "2026-12-15"),
            201),
        "35000");
    var cheque =
        c.post(
            path,
            Map.of(
                "type",
                "YOU_GOT",
                "amountPaise",
                "40000",
                "entryDate",
                "2026-12-16",
                "paymentMode",
                "CHEQUE"),
            201);
    balance(cheque, "-5000");
    assertEquals("5000", cheque.get("advancePaise").asString());
    var bounce = Map.of("entryDate", "2026-12-17", "reason", "Bounced cheque");
    var reverse = path + "/" + id(cheque) + "/reversals";
    balance(c.post(reverse, bounce, 201), "35000");
    c.post(reverse, bounce, 409);
    var corrected =
        c.post(
            path + "/" + id(b) + "/corrections",
            Map.of(
                "reason",
                "Correct bill",
                "replacement",
                Map.of("type", "YOU_GAVE", "amountPaise", "75000", "entryDate", "2026-12-18")),
            201);
    balance(corrected, "30000");
    assertEquals(2, corrected.get("entries").size());
    assertEquals("2026-12-20", c.get(account, 200).get("oldestDue").asString());
    var statement = c.get(account + "/statement?from=2026-12-14&to=2026-12-18&limit=2", 200);
    assertEquals("8", statement.get("snapshot").asString());
    assertEquals("2", statement.get("nextCursor").asString());
    assertEquals(
        json.valueToTree(
            Map.of(
                "openingPaise",
                "130000",
                "givenPaise",
                "75000",
                "gotPaise",
                "130000",
                "adjustmentsPaise",
                "-45000",
                "excludedNetPaise",
                "0",
                "closingPaise",
                "30000")),
        statement.get("summary"));
    assertEquals("30000", statement.at("/items/0/runningBalancePaise").asString());
    assertEquals(
        "30000", c.get(root + "/accounts?status=DUE", 200).at("/totals/receivePaise").asString());
    try (var cx = db.getConnection()) {
      var s = cx.createStatement();
      assertThrows(
          java.sql.SQLException.class, () -> s.execute("delete from ledger_entries where false"));
      assertThrows(
          java.sql.SQLException.class,
          () -> s.execute("update payment_allocations set amount=1 where false"));
    }
  }

  @Test
  void concurrentRetriesAndLimitsAreSerialisedAndCrossTenantAccountsAreHidden() throws Exception {
    var c = new Client();
    c.register();
    String root = "/businesses/" + c.business(),
        account =
            addContact(
                c, root, "CUSTOMER", Map.of("creditLimitPaise", "500", "limitAction", "BLOCK")),
        path = account + "/entries";
    var input = Map.of("type", "YOU_GAVE", "amountPaise", "300", "entryDate", "2026-12-10");
    var key = UUID.randomUUID();
    try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var one = pool.submit(() -> c.send("POST", path, input, key, 201));
      var two = pool.submit(() -> c.send("POST", path, input, key, 201));
      assertEquals(one.get(), two.get());
    }
    c.post(path, input, 409);
    c.send(
        "POST",
        path,
        Map.of("type", "YOU_GAVE", "amountPaise", "1", "entryDate", "2026-12-10"),
        key,
        409);
    assertEquals(1, c.get(account + "/statement", 200).get("items").size());
    var other =
        "/businesses/"
            + c.business()
            + "/accounts/"
            + account.substring(account.lastIndexOf('/') + 1);
    c.get(other + "/statement", 404);
    c.post(other + "/entries", input, 404);
    c.post(path, Map.of("type", "YOU_GAVE", "amountPaise", "1.25", "entryDate", "2026-12-11"), 400);
    c.post(
        path,
        Map.of("type", "YOU_GAVE", "amountPaise", "9223372036854775808", "entryDate", "2026-12-11"),
        400);
  }

  @Test
  void manualAllocationAndRollbackOnInvalidReplacement() throws Exception {
    var c = new Client();
    c.register();
    var account = addContact(c, "/businesses/" + c.business(), "SUPPLIER", Map.of());
    var path = account + "/entries";
    var input = Map.of("type", "BOUGHT_ON_CREDIT", "amountPaise", "200", "entryDate", "2026-12-10");
    var a = c.post(path, input, 201);
    var b = c.post(path, input, 201);
    var result =
        c.post(
            path,
            Map.of(
                "type",
                "YOU_PAID",
                "amountPaise",
                "250",
                "entryDate",
                "2026-12-11",
                "paymentMode",
                "UPI",
                "allocationMode",
                "MANUAL",
                "allocations",
                List.of(Map.of("dueEntryId", id(b), "amountPaise", "200"))),
            201);
    assertEquals(id(b), result.at("/allocations/0/dueEntryId").asString());
    balance(result, "150");
    c.post(
        path + "/" + id(a) + "/corrections",
        Map.of(
            "reason",
            "Bad correction",
            "replacement",
            Map.of("type", "YOU_GAVE", "amountPaise", "500", "entryDate", "2026-12-15")),
        422);
    c.post(path + "/" + id(b) + "/reversals", Map.of("reason", "Would invalidate allocation"), 409);
    assertEquals(3, c.get(account + "/statement", 200).get("items").size());
    balance(c.get(account, 200), "150");
  }
}
