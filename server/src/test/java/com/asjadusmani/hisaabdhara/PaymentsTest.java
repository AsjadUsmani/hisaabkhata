package com.asjadusmani.hisaabdhara;

import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.shared.Vault;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

class PaymentsTest extends IntegrationSupport {
  @Autowired Vault vault;
  Client owner;
  String b, root, account, accountId, endpoint;

  @BeforeEach
  void setup() throws Exception {
    owner = new Client();
    owner.register();
    b =
        owner
            .post(
                "/businesses",
                Map.of("name", "A & B Stores", "type", "Retail", "upiId", "example@bank"),
                201)
            .get("id")
            .asString();
    root = "/businesses/" + b;
    endpoint =
        owner
            .send("PATCH", root + "/gateway", Map.of("enabled", true), UUID.randomUUID(), 200)
            .get("endpoint")
            .asString();
    accountId =
        owner
            .post(
                root + "/customers",
                Map.of(
                    "profile",
                    Map.of("name", "Payee", "mobile", "+919876543210"),
                    "account",
                    Map.of("kind", "CUSTOMER")),
                201)
            .at("/accounts/0/id")
            .asString();
    account = root + "/accounts/" + accountId;
    owner.post(
        account + "/entries",
        Map.of("type", "YOU_GAVE", "entryDate", "2026-01-01", "amountPaise", "80050"),
        201);
  }

  JsonNode request(String mode) throws Exception {
    return owner.post(
        account + "/payment-requests", Map.of("amountPaise", "80050", "mode", mode), 201);
  }

  String path(JsonNode r) {
    return root + "/payment-requests/" + r.get("id").asString();
  }

  void balance(String amount) throws Exception {
    assertEquals(
        amount, owner.get(account + "/statement", 200).at("/summary/closingPaise").asString());
  }

  String token(JsonNode r) {
    return r.get("checkoutUrl").asString().split("#")[1];
  }

  String decode(String image) throws Exception {
    var qr =
        ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(image.split(",")[1])));
    int w = qr.getWidth(), h = qr.getHeight();
    var input = new RGBLuminanceSource(w, h, qr.getRGB(0, 0, w, h, null, 0, w));
    return new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(input))).getText();
  }

  @Test
  void upiIsManualAndReferencesCannotBeReused() throws Exception {
    var r = request("UPI");
    String uri = r.at("/qr/uri").asString();
    assertEquals(uri, decode(r.at("/qr/image").asString()));
    assertTrue(uri.contains("pa=example%40bank&pn=A%20%26%20B%20Stores&tr="));
    assertTrue(uri.endsWith("&am=800.50&cu=INR"));
    assertFalse(
        decode(owner.get(root + "/counter-qr", 200).get("image").asString()).contains("&am="));
    balance("80050");
    String url = path(r) + "/confirmations";
    owner.post(
        url, Map.of("amountPaise", "30000", "reference", "UTR123456", "checkedBank", false), 400);
    var body = Map.of("amountPaise", "30000", "reference", "UTR123456", "checkedBank", true);
    var k = UUID.randomUUID();
    var posted = owner.send("POST", url, body, k, 201);
    assertEquals(posted, owner.send("POST", url, body, k, 201));
    owner.post(url, body, 409);
    owner.post(path(request("UPI")) + "/confirmations", body, 409);
    balance("50050");
    assertTrue(owner.get(path(r), 200).at("/qr/uri").asString().contains("am=500.50"));
    owner.post(
        account + "/entries/" + posted.get("entryId").asString() + "/reversals",
        Map.of("reason", "Not allowed"),
        409);
    owner.post(path(r) + "/cancel", null, 200);
    owner.post(url, Map.of("amountPaise", "1", "reference", "NEW1234", "checkedBank", true), 409);
  }

  @Test
  void manualReceiptCanAttachWithoutASecondPosting() throws Exception {
    var r = request("UPI");
    var previous =
        owner
            .post(
                account + "/entries",
                Map.of(
                    "type",
                    "YOU_GOT",
                    "amountPaise",
                    "80050",
                    "entryDate",
                    "2026-01-02",
                    "paymentMode",
                    "UPI",
                    "reference",
                    "UTR888888"),
                201)
            .at("/entries/0/id")
            .asString();
    var input =
        new LinkedHashMap<String, Object>(
            Map.of("amountPaise", "80050", "reference", "utr888888", "checkedBank", true));
    assertEquals(
        previous, owner.post(path(r) + "/matches", input, 200).at("/0/entryId").asString());
    owner.post(path(r) + "/confirmations", input, 409);
    input.put("existingEntryId", previous);
    owner.post(path(r) + "/confirmations", input, 201);
    assertEquals(2, owner.get(account + "/statement", 200).get("items").size());
    balance("0");
  }

  String secret() throws Exception {
    try (var c = db.getConnection()) {
      c.setAutoCommit(false);
      var s = c.prepareStatement("select set_config('hd.business',?,true)");
      s.setString(1, b);
      s.execute();
      var q = c.prepareStatement("select secret from gateways where business_id=?");
      q.setObject(1, UUID.fromString(b));
      var rows = q.executeQuery();
      assertTrue(rows.next());
      return vault.open("gateway/" + b, rows.getString(1));
    }
  }

  Map<String, Object> event(JsonNode r, String amount) {
    return new LinkedHashMap<>(
        Map.of(
            "eventId",
            UUID.randomUUID(),
            "endpoint",
            endpoint,
            "environment",
            "TEST",
            "kind",
            "SUCCESS",
            "requestId",
            r.get("id").asString(),
            "paymentId",
            "txn_" + UUID.randomUUID(),
            "amountPaise",
            amount,
            "currency",
            "INR",
            "occurredAt",
            Instant.now()));
  }

  String sendEvent(Map<String, Object> e, boolean change, long delta, int status) throws Exception {
    String timestamp = "" + (System.currentTimeMillis() + delta);
    String jsonBody = json.writeValueAsString(e);
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    String signature =
        Base64.getEncoder()
            .encodeToString(mac.doFinal((timestamp + jsonBody).getBytes(StandardCharsets.UTF_8)));
    var req =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:" + port + "/api/v1/webhooks/payments/sandbox/" + endpoint))
            .header("Content-Type", "application/json")
            .header("x-webhook-signature", signature)
            .header("x-webhook-timestamp", timestamp)
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody + (change ? " " : "")))
            .build();
    var result = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
    assertEquals(status, result.statusCode(), result.body());
    return json.readTree(result.body()).path("status").asString("");
  }

  @Test
  void verifyRawBodyAndDeduplicateBothEventAndTransaction() throws Exception {
    var r = request("SANDBOX");
    var e = event(r, "30000");
    sendEvent(e, true, 0, 401);
    sendEvent(e, false, -600000, 401);
    e.put("currency", "USD");
    sendEvent(e, false, 0, 400);
    e.put("currency", "INR");
    e.put("endpoint", UUID.randomUUID());
    sendEvent(e, false, 0, 400);
    e.put("endpoint", endpoint);
    e.put("environment", "LIVE");
    sendEvent(e, false, 0, 400);
    e.put("environment", "TEST");
    balance("80050");
    assertEquals("CREDITED", sendEvent(e, false, 0, 200));
    assertEquals("DUPLICATE", sendEvent(e, false, 0, 200));
    e.put("amountPaise", "30001");
    sendEvent(e, false, 0, 409);
    e.put("amountPaise", "30000");
    e.put("eventId", UUID.randomUUID());
    assertEquals("DUPLICATE", sendEvent(e, false, 0, 200));
    balance("50050");
    assertEquals("PARTIAL", owner.get(path(r), 200).get("state").asString());
    sendEvent(event(r, "55050"), false, 0, 200);
    assertEquals("OVERPAID", owner.get(path(r), 200).get("state").asString());
    balance("-5000");
  }

  void await(String path, String field, String expected) throws Exception {
    for (int i = 0; i < 80; i++) {
      if (expected.equals(owner.get(path, 200).path(field).asString(""))) return;
      Thread.sleep(150);
    }
    fail("Timed out waiting for " + field + " = " + expected);
  }

  void simulate(JsonNode r, String kind) throws Exception {
    var c = new Client();
    c.post(
        "/public/checkout/attempts",
        Map.of("token", token(r), "amountPaise", "80050", "outcome", kind),
        202);
  }

  @Test
  void failedAttemptsNeverCreditAndRefundsAreBounded() throws Exception {
    var r = request("SANDBOX");
    simulate(r, "FAILED");
    await(path(r), "lastEvent", "FAILED");
    balance("80050");
    simulate(r, "SUCCESS");
    await(path(r), "state", "PAID");
    balance("0");
    var payment = owner.get(path(r) + "/payments", 200).at("/items/0/id").asString();
    String refund = root + "/payments/" + payment + "/refunds";
    var key = UUID.randomUUID();
    var amount = Map.of("amountPaise", "30000", "reason", "Returned part");
    var first = owner.send("POST", refund, amount, key, 202);
    assertEquals(first, owner.send("POST", refund, amount, key, 202));
    owner.post(refund, Map.of("amountPaise", "50051", "reason", "Too much"), 409);
    await(path(r), "state", "PARTLY_REFUNDED");
    balance("30000");
    owner.post(refund, Map.of("amountPaise", "50050", "reason", "Returned rest"), 202);
    await(path(r), "state", "REFUNDED");
    balance("80050");
    assertEquals(5, owner.get(account + "/statement", 200).get("items").size());
  }

  @Test
  void reconciliationRecoversMissedCallbackOnce() throws Exception {
    var r = request("SANDBOX");
    simulate(r, "MISSED");
    balance("80050");
    for (String expected : List.of("1", "0")) {
      var job =
          root + "/jobs/" + owner.post(root + "/reconciliations", null, 202).get("id").asString();
      await(job, "state", "DONE");
      assertEquals(expected, owner.get(job, 200).get("recovered").asString());
      balance("0");
    }
  }

  @Test
  void crossTenantAndLateEventsAreIsolated() throws Exception {
    var r = request("SANDBOX");
    String foreign = "/businesses/" + owner.business();
    owner.get(foreign + "/payment-requests/" + r.get("id").asString(), 404);
    owner.post(
        foreign + "/accounts/" + accountId + "/payment-requests",
        Map.of("mode", "UPI", "amountPaise", "1"),
        404);
    var outsider = new Client();
    outsider.register();
    outsider.get(path(r), 404);
    owner.post(path(r) + "/cancel", null, 200);
    assertEquals("REVIEW", sendEvent(event(r, "80050"), false, 0, 200));
    balance("80050");
  }
}
