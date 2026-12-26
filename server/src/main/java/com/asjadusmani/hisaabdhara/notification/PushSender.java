package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.shared.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** An empty Web Push signal keeps ledger data and customer identities off the lock screen. */
@Service
class PushSender {
  private final String publicKey, contact;
  private final PrivateKey privateKey;
  private final ObjectMapper json;
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

  PushSender(
      ObjectMapper json,
      @Value("${HD_PUSH_PUBLIC:}") String publicKey,
      @Value("${HD_PUSH_PRIVATE:}") String privateKey,
      @Value("${HD_PUSH_SUBJECT:}") String contact)
      throws Exception {
    this.json = json;
    this.contact = contact;
    this.publicKey = publicKey;
    this.privateKey =
        privateKey.isEmpty()
            ? null
            : KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
  }

  String key() {
    return privateKey != null
            && contact.startsWith("mailto:")
            && publicKey.matches("[A-Za-z0-9_-]{87}")
        ? publicKey
        : null;
  }

  static URI endpoint(String address) {
    try {
      URI uri = URI.create(address);
      if ("https".equals(uri.getScheme())
          && uri.getHost() != null
          && uri.getUserInfo() == null
          && uri.getPort() == -1
          && uri.getFragment() == null
          && uri.getPath().length() > 8
          && Set.of("fcm.googleapis.com", "updates.push.services.mozilla.com", "web.push.apple.com")
              .contains(uri.getHost())) return uri;
    } catch (IllegalArgumentException ex) {
      throw invalid();
    }
    throw invalid();
  }

  static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  int signal(String address) {
    try {
      var uri = endpoint(address);
      String claims =
          encode(
              json.writeValueAsBytes(
                  Map.of(
                      "aud",
                      "https://" + uri.getHost(),
                      "exp",
                      Instant.now().plusSeconds(3600).getEpochSecond(),
                      "sub",
                      contact)));
      String header =
          encode(json.writeValueAsBytes(Map.of("typ", "JWT", "alg", "ES256"))) + "." + claims;
      var sig = Signature.getInstance("SHA256withECDSAinP1363Format");
      sig.initSign(privateKey);
      sig.update(header.getBytes(StandardCharsets.US_ASCII));
      String jwt = header + "." + encode(sig.sign());
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(6))
              .header("Authorization", "vapid t=" + jwt + ", k=" + publicKey)
              .header("TTL", "120")
              .POST(HttpRequest.BodyPublishers.noBody())
              .build();
      return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return 0;
    } catch (Exception ex) {
      return 0;
    }
  }
}
