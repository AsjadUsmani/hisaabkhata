package com.asjadusmani.hisaabdhara.auth;

import com.asjadusmani.hisaabdhara.shared.Failure;
import com.yubico.webauthn.*;
import com.yubico.webauthn.data.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.*;

@Repository
class CredentialStore implements CredentialRepository {
  private final JdbcClient sql;

  CredentialStore(JdbcClient sql) {
    this.sql = sql;
  }

  static ByteArray handle(String id) {
    return new ByteArray(id.getBytes(StandardCharsets.US_ASCII));
  }

  @Override
  public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String username) {
    return Set.copyOf(
        sql.sql("select credential from passkeys where user_id=?")
            .param(UUID.fromString(username))
            .query(
                (r, i) ->
                    PublicKeyCredentialDescriptor.builder()
                        .id(new ByteArray(r.getBytes(1)))
                        .build())
            .list());
  }

  @Override
  public Optional<ByteArray> getUserHandleForUsername(String user) {
    if (getCredentialIdsForUsername(user).isEmpty()) return Optional.empty();
    return Optional.of(handle(user));
  }

  @Override
  public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
    String id = new String(userHandle.getBytes(), StandardCharsets.US_ASCII);
    try {
      return getUserHandleForUsername(id).map(value -> id);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }

  @Override
  public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
    return lookupAll(credentialId).stream()
        .filter(c -> c.getUserHandle().equals(userHandle))
        .findFirst();
  }

  @Override
  public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
    return Set.copyOf(
        sql.sql("select user_id,public_key,counter from passkeys where credential=?")
            .param(credentialId.getBytes())
            .query(
                (r, i) ->
                    RegisteredCredential.builder()
                        .credentialId(credentialId)
                        .userHandle(handle(r.getString(1)))
                        .publicKeyCose(new ByteArray(r.getBytes(2)))
                        .signatureCount(r.getLong(3))
                        .build())
            .list());
  }
}

@RestController
@RequestMapping("/api/v1/auth/passkeys")
class Passkeys {
  private final RelyingParty rp;
  private final JdbcClient sql;
  private final Sessions sessions;
  private final StringRedisTemplate redis;
  private final ObjectMapper json;

  Passkeys(
      @Value("${hd.origin}") String origin,
      CredentialStore store,
      JdbcClient sql,
      Sessions sessions,
      StringRedisTemplate redis,
      ObjectMapper json) {
    this.sql = sql;
    this.sessions = sessions;
    this.redis = redis;
    this.json = json;
    rp =
        RelyingParty.builder()
            .identity(
                RelyingPartyIdentity.builder()
                    .id(URI.create(origin).getHost())
                    .name("Hisaabdhara")
                    .build())
            .credentialRepository(store)
            .origins(Set.of(origin))
            .build();
  }

  enum Purpose {
    REGISTER,
    AUTHENTICATE,
    UNLOCK
  }

  record Begin(@NotNull Purpose purpose) {}

  record Options(UUID challengeId, JsonNode options) {}

  record Finish(@NotNull UUID challengeId, @NotNull JsonNode credential) {}

  record Challenge(Purpose purpose, UUID device, String request) {}

  private void requireRecent(Actor actor) {
    if (actor == null || actor.locked()) throw Failure.denied();
    if (!sql.sql(
            "select exists(select 1 from devices where id=? and user_id=? and"
                + " authenticated_at>now()-interval '5 minutes' and not revoked)")
        .params(actor.deviceId(), actor.id())
        .query(Boolean.class)
        .single()) throw new Failure(403, "REAUTHENTICATE");
  }

  @PostMapping("/options")
  Options begin(
      @Valid @RequestBody Begin input, @AuthenticationPrincipal Actor actor, HttpServletRequest req)
      throws Exception {
    String limit = "webauthn:" + req.getRemoteAddr() + ":" + System.currentTimeMillis() / 60000;
    if (redis.opsForValue().increment(limit) > 40) throw new Failure(429, "RATE_LIMITED");
    redis.expire(limit, Duration.ofMinutes(2));
    UUID key = UUID.randomUUID();
    UUID device = actor == null ? null : actor.deviceId();
    String state, options;
    if (input.purpose() == Purpose.REGISTER) {
      requireRecent(actor);
      String id = actor.id().toString();
      var identity =
          UserIdentity.builder()
              .name(id)
              .displayName("Hisaabdhara " + id.substring(0, 8))
              .id(CredentialStore.handle(id))
              .build();
      var creation =
          rp.startRegistration(
              StartRegistrationOptions.builder()
                  .user(identity)
                  .authenticatorSelection(
                      AuthenticatorSelectionCriteria.builder()
                          .residentKey(ResidentKeyRequirement.REQUIRED)
                          .userVerification(UserVerificationRequirement.REQUIRED)
                          .build())
                  .build());
      state = creation.toJson();
      options = creation.toCredentialsCreateJson();
    } else {
      if (input.purpose() == Purpose.UNLOCK && (actor == null || !actor.locked()))
        throw Failure.denied();
      var builder =
          StartAssertionOptions.builder().userVerification(UserVerificationRequirement.REQUIRED);
      if (input.purpose() == Purpose.UNLOCK) builder.username(actor.id().toString());
      var assertion = rp.startAssertion(builder.build());
      state = assertion.toJson();
      options = assertion.toCredentialsGetJson();
    }
    redis
        .opsForValue()
        .set(
            "pk:" + key,
            json.writeValueAsString(new Challenge(input.purpose(), device, state)),
            Duration.ofMinutes(2));
    return new Options(key, json.readTree(options).get("publicKey"));
  }

  @PostMapping("/verify")
  @Transactional
  Sessions.SignedIn finish(
      @RequestBody @Valid Finish input,
      @AuthenticationPrincipal Actor actor,
      HttpServletRequest req,
      HttpServletResponse res) {
    String state = redis.opsForValue().getAndDelete("pk:" + input.challengeId());
    if (state == null) throw new Failure(422, "CODE_INVALID_OR_EXPIRED");
    var c = json.readValue(state, Challenge.class);
    if (!Objects.equals(c.device(), actor == null ? null : actor.deviceId()))
      throw Failure.denied();
    if (c.purpose() == Purpose.REGISTER) {
      requireRecent(actor);
      RegistrationResult result;
      try {
        var creation = PublicKeyCredentialCreationOptions.fromJson(c.request());
        result =
            rp.finishRegistration(
                FinishRegistrationOptions.builder()
                    .request(creation)
                    .response(
                        PublicKeyCredential.parseRegistrationResponseJson(
                            input.credential().toString()))
                    .build());
      } catch (Exception ex) {
        throw new Failure(422, "PASSKEY_INVALID");
      }
      if (!result.isUserVerified()) throw Failure.denied();
      sql.sql("insert into passkeys(credential,user_id,public_key,counter) values(?,?,?,?)")
          .params(
              result.getKeyId().getId().getBytes(),
              actor.id(),
              result.getPublicKeyCose().getBytes(),
              result.getSignatureCount())
          .update();
      sessions.audit(actor.id(), "PASSKEY_REGISTERED");
      return sessions.renew(actor, res);
    }
    AssertionResult result;
    try {
      result =
          rp.finishAssertion(
              FinishAssertionOptions.builder()
                  .request(AssertionRequest.fromJson(c.request()))
                  .response(
                      PublicKeyCredential.parseAssertionResponseJson(input.credential().toString()))
                  .build());
    } catch (Exception ex) {
      throw new Failure(422, "PASSKEY_INVALID");
    }
    if (!result.isSuccess() || !result.isUserVerified()) throw Failure.denied();
    var user = UUID.fromString(result.getUsername());
    if (sql.sql(
                "update passkeys set counter=? where credential=? and user_id=? and (counter<? or"
                    + " (counter=0 and ?=0))")
            .params(
                result.getSignatureCount(),
                result.getCredential().getCredentialId().getBytes(),
                user,
                result.getSignatureCount(),
                result.getSignatureCount())
            .update()
        != 1) throw Failure.denied();
    if (c.purpose() == Purpose.UNLOCK) {
      if (actor == null || !user.equals(actor.id())) throw Failure.denied();
      return sessions.renew(actor, res);
    }
    return sessions.start(user, req, res);
  }
}
