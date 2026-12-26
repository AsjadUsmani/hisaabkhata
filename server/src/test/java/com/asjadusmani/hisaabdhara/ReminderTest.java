package com.asjadusmani.hisaabdhara;

import static com.asjadusmani.hisaabdhara.ledger.Journal.ZONE;
import static org.junit.jupiter.api.Assertions.*;

import com.asjadusmani.hisaabdhara.notification.NoticeWorker;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.test.util.AopTestUtils;
import tools.jackson.databind.JsonNode;

@Import(ReminderTest.Day.class)
class ReminderTest extends IntegrationSupport {
  @TestConfiguration
  static class Day {
    @Bean
    @Primary
    Clock businessDay() {
      return Clock.fixed(LocalDate.now(ZONE).atTime(11, 0).atZone(ZONE).toInstant(), ZONE);
    }
  }

  @Autowired NoticeWorker worker;
  Client owner;
  String root, account, id;

  @BeforeEach
  void setUp() throws Exception {
    owner = new Client();
    owner.register();
    root =
        "/businesses/"
            + owner
                .post(
                    "/businesses",
                    Map.of("name", "A & B Stores", "type", "Retail", "upiId", "example@bank"),
                    201)
                .get("id")
                .asString();
    id =
        owner
            .post(
                root + "/customers",
                Map.of(
                    "profile",
                    Map.of(
                        "name",
                        "Customer <A>",
                        "email",
                        "customer@example.org",
                        "mobile",
                        "+919876543210",
                        "tags",
                        List.of("local")),
                    "account",
                    Map.of("kind", "CUSTOMER")),
                201)
            .at("/accounts/0/id")
            .asString();
    account = root + "/accounts/" + id;
    owner.post(
        account + "/entries",
        Map.of(
            "type",
            "YOU_GAVE",
            "amountPaise",
            "12500050",
            "entryDate",
            "2026-01-01",
            "dueDate",
            LocalDate.now(ZONE).toString()),
        201);
  }

  void dispatch() {
    ((NoticeWorker) AopTestUtils.getUltimateTargetObject(worker)).dispatch();
  }

  void permission(String channel, boolean grant) throws Exception {
    owner.post(
        account + "/consents",
        Map.of(
            "language",
            "en",
            "channel",
            channel,
            "granted",
            grant,
            "evidence",
            "Test consent recorded in shop"),
        200);
  }

  Map<String, Object> plan() {
    return Map.of(
        "accountId",
        id,
        "minimumPaise",
        "1",
        "attachPdf",
        true,
        "channels",
        List.of("EMAIL", "SMS", "WHATSAPP"));
  }

  JsonNode preview() throws Exception {
    return owner.post(root + "/reminders/previews", plan(), 200);
  }

  void queue() throws Exception {
    var p = preview();
    assertEquals(1, p.get("eligible").asInt());
    String path = root + "/reminders/runs";
    var key = UUID.randomUUID();
    var payload = Map.of("previewId", p.get("id").asString());
    var first = owner.send("POST", path, payload, key, 200);
    assertEquals(1, first.get("queued").asInt());
    assertEquals(first, owner.send("POST", path, payload, key, 200));
    owner.post(path, payload, 409);
  }

  JsonNode messages() throws Exception {
    return owner.get(root + "/messages", 200).get("items");
  }

  @Test
  void sandboxStatementOptOutAndCaps() throws Exception {
    assertEquals(0, preview().get("eligible").asInt());
    permission("EMAIL", true);
    queue();
    queue();
    dispatch();
    dispatch();
    var list = messages();
    assertEquals(2, list.size());
    var msg =
        list.valueStream()
            .filter(r -> "SIMULATED".equals(r.get("state").asString()))
            .findFirst()
            .orElseThrow();
    assertEquals(
        1,
        list.valueStream().filter(r -> "DAILY_CAP".equals(r.path("reason").asString(""))).count());
    assertEquals("SIMULATED", msg.get("state").asString());
    String path = root + "/messages/" + msg.get("id").asString();
    var mail = owner.get(path + "/sandbox", 200);
    assertTrue(mail.get("text").asString().contains("₹1,25,000.50"));
    assertTrue(mail.get("html").asString().contains("&lt;A&gt;"));
    assertTrue(mail.get("pdf").asString().startsWith("JVBER"));
    owner.post(path + "/retry", null, 409);
    assertEquals(0, preview().get("eligible").asInt());
    var visitor = new Client();
    visitor.statement =
        visitor
            .post(
                "/public/sessions",
                Map.of("token", mail.get("statementUrl").asString().split("#")[1]),
                201)
            .get("linkId")
            .asString();
    assertTrue(visitor.get("/public/statement", 200).get("allowPayment").asBoolean());
    visitor.post("/public/opt-outs", null, 200);
    assertFalse(owner.get(account + "/consents", 200).at("/items/0/granted").asBoolean());
  }

  @Test
  void paidOrWithdrawnBeforeDispatch() throws Exception {
    permission("EMAIL", true);
    queue();
    permission("EMAIL", false);
    dispatch();
    assertEquals("OPTED_OUT", messages().at("/0/state").asString());
    permission("SMS", true);
    queue();
    owner.post(
        account + "/entries",
        Map.of(
            "type",
            "YOU_GOT",
            "amountPaise",
            "12500050",
            "paymentMode",
            "CASH",
            "entryDate",
            "2026-01-02"),
        201);
    dispatch();
    assertEquals("PAID", messages().at("/0/reason").asString());
    var inbox = owner.get(root + "/notifications", 200);
    assertEquals("PAYMENT", inbox.at("/items/0/kind").asString());
    owner.post(root + "/notifications/" + inbox.at("/items/0/id").asString() + "/read", null, 200);
    assertTrue(owner.get(root + "/notifications", 200).at("/items/0/seen").asBoolean());
  }

  @Test
  void fallbackCostsChatAndTenantBoundaries() throws Exception {
    permission("SMS", true);
    owner.post(root + "/rates", Map.of("channel", "SMS", "ratePaise", "22"), 200);
    assertEquals("22", preview().get("estimatedPaise").asString());
    assertEquals("SMS", preview().at("/groups/0/channel").asString());
    permission("WHATSAPP", true);
    var chat = owner.post(account + "/click-to-chat", null, 200);
    assertTrue(chat.get("url").asString().startsWith("https://wa.me/919876543210?text="));
    owner.post(root + "/messages/" + chat.get("id").asString() + "/opened", null, 200);
    assertEquals("OPENED", messages().at("/0/state").asString());
    Client outsider = new Client();
    outsider.register();
    outsider.get(root + "/messages", 404);
    outsider.get(account + "/consents", 404);
    owner.post("/businesses/" + owner.business() + "/reminders/previews", plan(), 404);
  }

  @Test
  void pausedRulesAndReapproval() throws Exception {
    permission("SMS", true);
    var body =
        Map.of(
            "trigger",
            "DUE",
            "enabled",
            true,
            "beforeDays",
            2,
            "name",
            "Due today",
            "plan",
            plan());
    owner.post(root + "/reminder-rules", body, 200);
    var job = (NoticeWorker) AopTestUtils.getUltimateTargetObject(worker);
    job.schedule();
    assertEquals(0, messages().size());
    owner.send(
        "PATCH", root + "/automation", Map.of("paused", false, "daily", 1), UUID.randomUUID(), 200);
    job.schedule();
    job.schedule();
    assertEquals(1, messages().size());
    owner.sendAtVersion(
        "PATCH",
        root + "/automation",
        Map.of("paused", true, "daily", 1),
        UUID.randomUUID(),
        200,
        1);
    dispatch();
    assertEquals("PAUSED", messages().at("/0/reason").asString());
    var t =
        owner.post(
            root + "/templates",
            Map.of(
                "channel",
                "SMS",
                "language",
                "en",
                "body",
                "Hello {name}, {business} has a balance of {amount}. View {link}"),
            200);
    assertEquals(0, preview().get("eligible").asInt());
    owner.post(root + "/templates/" + t.get("id").asString() + "/submissions", null, 200);
    assertEquals(1, preview().get("eligible").asInt());
  }

  @Test
  void disabledMethodCannotSendAReviewedBatchAndLiveIsUnavailable() throws Exception {
    permission("EMAIL", true);
    queue();
    owner.send("PATCH", root + "/channels/EMAIL", Map.of("mode", "RESEND"), UUID.randomUUID(), 409);
    owner.send("PATCH", root + "/channels/EMAIL", Map.of("mode", "OFF"), UUID.randomUUID(), 200);
    dispatch();
    assertEquals("CANCELLED", messages().at("/0/state").asString());
    assertEquals(0, preview().get("eligible").asInt());
  }

  @Test
  void versionedAlertChoicesSuppressMutedEvents() throws Exception {
    var input =
        Map.of(
            "muted",
            List.of("PAYMENT"),
            "push",
            List.of(),
            "email",
            List.of(),
            "whatsapp",
            List.of());
    owner.send("PATCH", root + "/notification-settings", input, UUID.randomUUID(), 200);
    owner.send("PATCH", root + "/notification-settings", input, UUID.randomUUID(), 409);
    owner.post(
        account + "/entries",
        Map.of(
            "type",
            "YOU_GOT",
            "amountPaise",
            "100",
            "paymentMode",
            "CASH",
            "entryDate",
            "2026-01-02"),
        201);
    assertTrue(owner.get(root + "/notifications", 200).get("items").isEmpty());
  }

  @Test
  void duplicateChatAndWaSandboxDoNotClaimDelivery() throws Exception {
    permission("WHATSAPP", true);
    queue();
    dispatch();
    var message = messages().get(0);
    assertEquals("SIMULATED", message.get("state").asString());
    var payload = owner.get(root + "/messages/" + message.get("id").asString() + "/sandbox", 200);
    assertTrue(payload.get("qr").asString().startsWith("data:image/png;base64,"));
    assertTrue(payload.get("text").asString().contains("/s#"));
    owner.post(account + "/click-to-chat", null, 409);
  }

  @Test
  void chatReplayCannotRevealUrlAfterWithdrawal() throws Exception {
    permission("WHATSAPP", true);
    var key = UUID.randomUUID();
    var path = account + "/click-to-chat";
    var first = owner.send("POST", path, null, key, 200);
    assertEquals(first, owner.send("POST", path, null, key, 200));
    permission("WHATSAPP", false);
    owner.send("POST", path, null, key, 409);
    assertEquals(1, messages().size());
  }
}
