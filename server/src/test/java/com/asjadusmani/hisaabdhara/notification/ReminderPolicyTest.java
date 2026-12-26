package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class ReminderPolicyTest {
  @Test
  void istWindow() {
    var start = Instant.parse("2026-12-26T03:30:00Z");
    assertFalse(inWindow(start.minusSeconds(1)));
    assertEquals(start, window(start.minusSeconds(1)));
    assertTrue(inWindow(start));
    var end = start.plus(Duration.ofHours(11));
    assertTrue(inWindow(end.minusSeconds(1)));
    assertFalse(inWindow(end));
    assertEquals(start.plus(Duration.ofDays(1)), window(end));
  }

  @Test
  void webhookRequiresRecentRawSignature() throws Exception {
    var now = Instant.now();
    String stamp = "" + now.getEpochSecond();
    var mac = Mac.getInstance("HmacSHA256");
    var key = new byte[32];
    new java.security.SecureRandom().nextBytes(key);
    mac.init(new SecretKeySpec(key, "HmacSHA256"));
    String secret = "whsec_" + Base64.getEncoder().encodeToString(key);
    var signature =
        "v1,"
            + Base64.getEncoder()
                .encodeToString(mac.doFinal(("delivery." + stamp + ".{}").getBytes()));
    Mailer.verifyWith(secret, "delivery", stamp, signature, "{}".getBytes(), now);
    assertThrows(
        RuntimeException.class,
        () -> Mailer.verifyWith(secret, "delivery", stamp, signature, "{} ".getBytes(), now));
    assertThrows(
        RuntimeException.class,
        () ->
            Mailer.verifyWith(
                secret, "delivery", stamp, signature, "{}".getBytes(), now.plusSeconds(301)));
    assertTrue(DeliveryLog.rank("SENT") < DeliveryLog.rank("DELIVERED"));
  }

  @Test
  void blockThreatsAndUnsafePushDestinations() {
    assertThrows(
        RuntimeException.class,
        () -> Templates.validate("Arrest {name} {business} {amount} {link}"));
    assertThrows(RuntimeException.class, () -> PushSender.endpoint("https://localhost/subscribe"));
    assertThrows(
        RuntimeException.class,
        () -> PushSender.endpoint("https://fcm.googleapis.com.evil.invalid/subscribe"));
    assertThrows(
        RuntimeException.class,
        () -> PushSender.endpoint("https://user@fcm.googleapis.com/subscribe"));
  }
}
