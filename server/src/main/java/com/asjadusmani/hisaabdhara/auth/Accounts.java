package com.asjadusmani.hisaabdhara.auth;

import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class Accounts {
  private final StringRedisTemplate cache;
  private final Vault vault;
  private final PasswordEncoder encoder;
  private final JdbcClient sql;
  private final Sessions sessions;
  private final ChallengeDelivery delivery;
  private final Clock clock;
  private final String dummy;
  private final boolean sandbox;

  Accounts(
      StringRedisTemplate cache,
      Vault vault,
      PasswordEncoder encoder,
      JdbcClient sql,
      Sessions sessions,
      ChallengeDelivery delivery,
      Clock clock,
      @Value("${hd.sandbox}") boolean sandbox) {
    this.cache = cache;
    this.vault = vault;
    this.encoder = encoder;
    this.sql = sql;
    this.sessions = sessions;
    this.delivery = delivery;
    this.clock = clock;
    this.sandbox = sandbox;
    this.dummy = encoder.encode(vault.token());
  }

  record EmailAddress(@Email @NotBlank @Size(max = 254) String email) {}

  record Credentials(
      @Email @NotBlank @Size(max = 254) String email,
      @NotBlank @Size(min = 12, max = 128) String password) {}

  record Token(@NotBlank @Size(max = 128) String token) {}

  record PasswordChange(
      @NotBlank @Size(max = 128) String token,
      @NotBlank @Size(min = 12, max = 128) String newPassword) {}

  record Mobile(
      @NotBlank @Pattern(regexp = "[+]91[6-9][0-9]{9}") String mobile,
      @Pattern(regexp = "SIGN_UP|SIGN_IN") @NotBlank String purpose) {}

  record Code(@NotNull UUID challengeId, @NotBlank @Pattern(regexp = "[0-9]{6}") String code) {}

  record Pin(@NotBlank @Pattern(regexp = "[0-9]{6}") String pin) {}

  record Challenge(UUID id, Instant expiresAt, Instant retryAt, String mode) {}

  record Identity(UUID id, String password) {}

  record Device(UUID id, String label, Instant lastActiveAt, boolean current, boolean locked) {}

  private String identifier(String contact) {
    return vault.digest("identity:" + contact.toLowerCase(Locale.ROOT));
  }

  private Optional<Identity> find(String contact) {
    return sql.sql("select id,password_hash from users where identifier=?")
        .param(identifier(contact))
        .query((rs, i) -> new Identity(rs.getObject(1, UUID.class), rs.getString(2)))
        .optional();
  }

  private void limit(String purpose, String contact, int max) {
    String key =
        "rate:"
            + purpose
            + ":"
            + vault.digest(contact)
            + ":"
            + clock.instant().getEpochSecond() / 60;
    Long count = cache.opsForValue().increment(key);
    if (count == null || count > max) throw new Failure(429, "RATE_LIMITED");
    if (count == 1) cache.expire(key, Duration.ofMinutes(2));
  }

  private Challenge challenge(String action, String contact, String extra, boolean send) {
    limit(action, contact, 4);
    UUID id = UUID.randomUUID();
    String code = action.equals("phone") ? vault.code() : vault.token();
    String key = action + ":" + vault.digest(action.equals("phone") ? id + ":" + code : code);
    if (send) {
      cache.opsForValue().set(key, vault.seal(key, contact + "\n" + extra), Duration.ofMinutes(5));
      delivery.deliver(id, contact, code);
    }
    return new Challenge(
        id,
        clock.instant().plusSeconds(300),
        clock.instant().plusSeconds(60),
        sandbox ? "SANDBOX" : "LIVE");
  }

  private String[] consume(String action, String secret) {
    String key = action + ":" + vault.digest(secret);
    String value = cache.opsForValue().getAndDelete(key);
    if (value == null) throw new Failure(422, "CODE_INVALID_OR_EXPIRED");
    return vault.open(key, value).split("\n", -1);
  }

  private UUID insert(String contact, String method, String hash) {
    UUID id = UUID.randomUUID();
    sql.sql("insert into users(id,identifier,contact,method,password_hash) values(?,?,?,?,?)")
        .params(id, identifier(contact), vault.seal(id.toString(), contact), method, hash)
        .update();
    return id;
  }

  @GetMapping("/auth/csrf")
  Map<String, Object> csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "sandbox", sandbox);
  }

  @PostMapping("/auth/register")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Challenge register(@Valid @RequestBody Credentials body, HttpServletRequest req) {
    limit("register-ip", req.getRemoteAddr(), 30);
    if (!sandbox) throw new Failure(503, "DELIVERY_NOT_CONFIGURED");
    return challenge(
        "register", body.email(), encoder.encode(body.password()), find(body.email()).isEmpty());
  }

  @PostMapping("/auth/verify-email")
  @Transactional
  Sessions.SignedIn verify(
      @Valid @RequestBody Token body, HttpServletRequest req, HttpServletResponse res) {
    String[] data = consume("register", body.token());
    return sessions.start(insert(data[0], "EMAIL", data[1]), req, res);
  }

  @PostMapping("/auth/login")
  Sessions.SignedIn login(
      @Valid @RequestBody Credentials body, HttpServletRequest req, HttpServletResponse res) {
    limit("login", identifier(body.email()), 8);
    limit("login-ip", req.getRemoteAddr(), 60);
    var user = find(body.email());
    if (!encoder.matches(body.password(), user.map(Identity::password).orElse(dummy))
        || user.isEmpty()) throw new Failure(401, "INVALID_CREDENTIALS");
    return sessions.start(user.get().id(), req, res);
  }

  @PostMapping("/auth/otp/challenges")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Challenge mobile(@Valid @RequestBody Mobile body, HttpServletRequest req) {
    limit("mobile-ip", req.getRemoteAddr(), 20);
    return challenge("phone", body.mobile(), body.purpose(), true);
  }

  @PostMapping("/auth/otp/verify")
  @Transactional
  Sessions.SignedIn otp(
      @Valid @RequestBody Code body, HttpServletRequest req, HttpServletResponse res) {
    limit("otp", body.challengeId().toString(), 5);
    limit("verify-ip", req.getRemoteAddr(), 30);
    String[] data = consume("phone", body.challengeId() + ":" + body.code());
    var identity = find(data[0]);
    if (identity.isEmpty() && data[1].equals("SIGN_IN")) throw new Failure(401, "ACCOUNT_REQUIRED");
    UUID user = identity.map(Identity::id).orElseGet(() -> insert(data[0], "PHONE", null));
    return sessions.start(user, req, res);
  }

  @PostMapping("/auth/password/forgot")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Challenge forgot(@Valid @RequestBody EmailAddress body, HttpServletRequest req) {
    limit("reset-ip", req.getRemoteAddr(), 20);
    if (!sandbox) throw new Failure(503, "DELIVERY_NOT_CONFIGURED");
    return challenge("reset", body.email(), "", find(body.email()).isPresent());
  }

  @PostMapping("/auth/password/reset")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reset(@Valid @RequestBody PasswordChange body) {
    var user = find(consume("reset", body.token())[0]).orElseThrow(Failure::auth);
    sql.sql("update users set password_hash=?,version=version+1 where id=?")
        .params(encoder.encode(body.newPassword()), user.id())
        .update();
    sql.sql("update devices set revoked=true where user_id=?").param(user.id()).update();
    sessions.audit(user.id(), "RESET_PASSWORD");
  }

  @PostMapping("/auth/refresh")
  Sessions.SignedIn refresh(HttpServletRequest req, HttpServletResponse res) {
    return sessions.rotate(req, res);
  }

  @GetMapping("/me")
  Sessions.User me(@AuthenticationPrincipal Actor actor) {
    return sessions.profile(actor.id());
  }

  @GetMapping("/auth/devices")
  Map<String, Object> devices(
      @AuthenticationPrincipal Actor actor,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam(required = false) UUID cursor) {
    int n = Math.clamp(limit, 1, 100);
    var list =
        sql.sql(
                "select id,label,last_active,locked from devices where user_id=? and not revoked"
                    + " and expires_at>now() and id>? order by id limit ?")
            .params(actor.id(), cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(
                (rs, i) ->
                    new Device(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getTimestamp(3).toInstant(),
                        actor.deviceId().equals(rs.getObject(1)),
                        rs.getBoolean(4)))
            .list();
    return list.size() > n
        ? Map.of("items", list.subList(0, n), "nextCursor", list.get(n - 1).id())
        : Map.of("items", list);
  }

  @PostMapping("/auth/devices/{deviceId}/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void revoke(@AuthenticationPrincipal Actor a, @PathVariable UUID deviceId) {
    if (sql.sql("update devices set revoked=true where user_id=? and id=?")
            .params(a.id(), deviceId)
            .update()
        == 0) throw Failure.hidden();
    sessions.audit(a.id(), "DEVICE_REVOKED");
  }

  @PostMapping("/auth/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void logout(@AuthenticationPrincipal Actor a, HttpServletResponse res) {
    revoke(a, a.deviceId());
    sessions.clear(res);
  }

  @PostMapping("/auth/logout-all")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void logoutAll(@AuthenticationPrincipal Actor a, HttpServletResponse res) {
    sql.sql("update devices set revoked=true where user_id=?").param(a.id()).update();
    sessions.audit(a.id(), "SIGN_OUT_ALL");
    sessions.clear(res);
  }

  @PostMapping("/auth/pin")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void pin(@AuthenticationPrincipal Actor a, @Valid @RequestBody Pin pin) {
    if (sql.sql("update devices set pin_hash=? where id=? and pin_hash is null")
            .params(encoder.encode(pin.pin()), a.deviceId())
            .update()
        == 0) throw new Failure(409, "PIN_ALREADY_SET");
  }

  @PostMapping("/auth/lock")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void lock(@AuthenticationPrincipal Actor a) {
    if (sql.sql("update devices set locked=true where id=? and pin_hash is not null")
            .param(a.deviceId())
            .update()
        == 0) throw new Failure(409, "SET_PIN_FIRST");
  }

  @PostMapping("/auth/unlock")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void unlock(@AuthenticationPrincipal Actor a, @Valid @RequestBody Pin pin) {
    limit("pin", a.deviceId().toString(), 5);
    String hash =
        sql.sql("select pin_hash from devices where id=? and locked")
            .param(a.deviceId())
            .query(String.class)
            .optional()
            .orElseThrow(Failure::denied);
    if (!encoder.matches(pin.pin(), hash)) throw new Failure(403, "INVALID_PIN");
    sql.sql("update devices set locked=false where id=?").param(a.deviceId()).update();
  }

  record Proof(@NotBlank @Size(max = 128) String password) {}

  @PostMapping("/auth/step-up")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void reauthenticate(@AuthenticationPrincipal Actor actor, @Valid @RequestBody Proof proof) {
    limit("reauthenticate", actor.id().toString(), 5);
    var hash =
        sql.sql("select password_hash from users where id=? and method='EMAIL'")
            .param(actor.id())
            .query(String.class)
            .optional()
            .orElseThrow(Failure::denied);
    if (!encoder.matches(proof.password(), hash)) throw Failure.denied();
    sql.sql("update devices set authenticated_at=now() where user_id=? and id=? and not revoked")
        .params(actor.id(), actor.deviceId())
        .update();
  }
}
