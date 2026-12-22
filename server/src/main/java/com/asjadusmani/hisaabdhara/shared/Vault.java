package com.asjadusmani.hisaabdhara.shared;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class Vault {
  private final SecureRandom random = new SecureRandom();
  private final SecretKeySpec encryption, lookup;

  public Vault(@Value("${hd.secret}") String secret) throws Exception {
    byte[] raw = Base64.getDecoder().decode(secret);
    if (raw.length != 32)
      throw new IllegalArgumentException("HD_SECRET must contain 32 random bytes in Base64");
    var mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(raw, "HmacSHA256"));
    encryption = new SecretKeySpec(mac.doFinal("encryption-v1".getBytes(UTF_8)), "AES");
    lookup = new SecretKeySpec(mac.doFinal("lookup-v1".getBytes(UTF_8)), "HmacSHA256");
  }

  public String token() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public String code() {
    return String.format(Locale.ROOT, "%06d", random.nextInt(1000000));
  }

  public String digest(String text) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(lookup);
      return HexFormat.of().formatHex(mac.doFinal(text.getBytes(UTF_8)));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException(ex);
    }
  }

  public String seal(String scope, String text) {
    try {
      byte[] nonce = new byte[12];
      random.nextBytes(nonce);
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, encryption, new GCMParameterSpec(128, nonce));
      cipher.updateAAD(scope.getBytes(UTF_8));
      byte[] data = cipher.doFinal(text.getBytes(UTF_8));
      return Base64.getEncoder()
          .encodeToString(ByteBuffer.allocate(12 + data.length).put(nonce).put(data).array());
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException(ex);
    }
  }

  public String open(String scope, String text) {
    try {
      byte[] data = Base64.getDecoder().decode(text);
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, encryption, new GCMParameterSpec(128, data, 0, 12));
      cipher.updateAAD(scope.getBytes(UTF_8));
      return new String(cipher.doFinal(data, 12, data.length - 12), UTF_8);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
