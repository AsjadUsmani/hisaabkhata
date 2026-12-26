package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.shared.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

interface ChannelAdapter {
  record Result(String state, String provider, String reason) {}

  Result send(String destination, Content content, String key);
}

final class LocalInbox implements ChannelAdapter {
  public Result send(String ignored, Content content, String key) {
    return new Result("SIMULATED", null, "LOCAL_ONLY");
  }
}

@Service
class Mailer implements ChannelAdapter {
  final JdbcClient db;
  final ObjectMapper json;
  private final String token, from, signing;
  private final boolean enabled;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

  Mailer(
      JdbcClient db,
      ObjectMapper json,
      @Value("${HD_RESEND_TOKEN:}") String token,
      @Value("${HD_RESEND_FROM:}") String from,
      @Value("${HD_RESEND_SIGNING:}") String signing,
      @Value("${HD_RESEND_ENABLED:false}") boolean enable,
      @Value("${hd.origin}") String origin,
      @Value("${hd.sandbox:false}") boolean sandbox) {
    this.db = db;
    this.json = json;
    this.token = token;
    this.from = from;
    this.signing = signing;
    enabled =
        enable
            && !sandbox
            && origin.startsWith("https://")
            && !token.isBlank()
            && from.contains("@")
            && signing.startsWith("whsec_");
  }

  boolean available() {
    return enabled;
  }

  // Count attempted API calls as well as accepted messages, shared across all businesses.
  boolean reserve(Instant now) {
    if (!enabled) return false;
    var day = now.atZone(ZoneOffset.UTC).toLocalDate();
    for (String bucket : List.of(day.toString(), YearMonth.from(day).toString())) {
      if (db.sql(
                  "insert into notice_budget values(?,1) on conflict(bucket) do update set"
                      + " used=notice_budget.used+1 where notice_budget.used<?")
              .params(bucket, bucket.length() == 10 ? 90 : 2700)
              .update()
          != 1) return false;
    }
    return true;
  }

  public Result send(String destination, Content content, String key) {
    if (!enabled) return new Result("FAILED", null, "CHANNEL_DISABLED");
    try {
      var payload = new LinkedHashMap<String, Object>();
      payload.put("to", List.of(destination));
      payload.put("from", from);
      payload.put("subject", content.subject());
      payload.put("text", content.text());
      payload.put("html", content.html());
      if (content.pdf() != null)
        payload.put(
            "attachments", List.of(Map.of("filename", "statement.pdf", "content", content.pdf())));
      var request =
          HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
              .timeout(Duration.ofSeconds(10))
              .header("Authorization", "Bearer " + token)
              .header("Content-Type", "application/json")
              .header("Idempotency-Key", key)
              .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)))
              .build();
      var res = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() / 100 == 2) {
        var id = UUID.fromString(json.readTree(res.body()).path("id").asString(""));
        return new Result("ACCEPTED", id.toString(), null);
      }
      if (Set.of(400, 401, 403, 422, 429).contains(res.statusCode()))
        return new Result("FAILED", null, "REJECTED_" + res.statusCode());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    } catch (Exception ex) {
      /* A lost response cannot prove rejection. */
    }
    return new Result("UNKNOWN", null, "CHECK_PROVIDER");
  }

  void verify(String id, String timestamp, String signatures, byte[] raw, Instant now) {
    if (!enabled) throw Failure.hidden();
    verifyWith(signing, id, timestamp, signatures, raw, now);
  }

  static void verifyWith(
      String signing, String id, String timestamp, String signatures, byte[] raw, Instant now) {
    try {
      if (!timestamp.matches("[0-9]{10}")
          || Math.abs(now.getEpochSecond() - Long.parseLong(timestamp)) > 300
          || !id.matches("[a-zA-Z0-9_-]{1,128}")) throw Failure.auth();
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(Base64.getDecoder().decode(signing.substring(6)), "HmacSHA256"));
      mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
      byte[] expected = mac.doFinal(raw);
      for (String sig : signatures.split(" "))
        if (sig.startsWith("v1,")
            && MessageDigest.isEqual(expected, Base64.getDecoder().decode(sig.substring(3))))
          return;
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw Failure.auth();
    }
    throw Failure.auth();
  }
}
