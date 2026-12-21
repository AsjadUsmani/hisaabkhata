package com.asjadusmani.hisaabdhara.auth;

import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Sessions {
  private final Vault vault;
  private final JdbcClient sql;
  private final Clock clock;
  private final boolean secure;

  Sessions(Vault vault, JdbcClient sql, Clock clock, @Value("${hd.origin}") String origin) {
    this.vault = vault;
    this.sql = sql;
    this.clock = clock;
    this.secure = origin.startsWith("https://");
  }

  private String cookie(HttpServletRequest req, String name) {
    return Arrays.stream(Optional.ofNullable(req.getCookies()).orElse(new Cookie[0]))
        .filter(c -> name.equals(c.getName()))
        .findFirst()
        .map(Cookie::getValue)
        .orElse("");
  }

  private void write(HttpServletResponse res, String name, String value, long seconds) {
    res.addHeader(
        "Set-Cookie",
        ResponseCookie.from(name, value)
            .secure(secure)
            .httpOnly(true)
            .path(name.equals("hd_refresh") ? "/api/v1/auth" : "/")
            .sameSite("Strict")
            .maxAge(seconds)
            .build()
            .toString());
  }

  Optional<Actor> identify(HttpServletRequest req) {
    String raw = cookie(req, "hd_access");
    if (raw.isEmpty()) return Optional.empty();
    return sql.sql(
            "select user_id,id,locked from devices where access_hash=? and access_until>now() and"
                + " expires_at>now() and not revoked")
        .param(vault.digest(raw))
        .query(
            (rs, i) ->
                new Actor(
                    rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3)))
        .optional();
  }

  void clear(HttpServletResponse res) {
    write(res, "hd_access", "", 0);
    write(res, "hd_refresh", "", 0);
  }

  record User(UUID id, String language, String maskedEmail, String maskedMobile) {}

  record SignedIn(User user, Instant expiresAt, UUID deviceId) {}

  User profile(UUID id) {
    return sql.sql("select method,contact from users where id=?")
        .param(id)
        .query(
            (rs, i) -> {
              boolean phone = rs.getString(1).equals("PHONE");
              String contact = vault.open(id.toString(), rs.getString(2));
              return new User(
                  id,
                  "en",
                  phone
                      ? null
                      : contact.charAt(0) + "•••" + contact.substring(contact.indexOf('@')),
                  phone ? "••••••" + contact.substring(contact.length() - 4) : null);
            })
        .single();
  }

  void audit(UUID user, String event) {
    sql.sql("insert into security_events(user_id,action) values(?,?)").params(user, event).update();
  }

  @Transactional
  public SignedIn start(UUID user, HttpServletRequest req, HttpServletResponse res) {
    UUID device = UUID.randomUUID();
    String ua = Objects.toString(req.getHeader("User-Agent"), "");
    String label =
        ua.contains("Android")
            ? "Android"
            : ua.contains("iPhone") ? "iPhone" : ua.contains("Windows") ? "Windows" : "Web browser";
    sql.sql(
            "insert into devices(id,user_id,access_hash,access_until,expires_at,label)"
                + " values(?,?,?,now(),now()+interval '30 days',?)")
        .params(device, user, vault.digest(vault.token()), label)
        .update();
    audit(user, "SIGN_IN");
    return issue(user, device, res);
  }

  private SignedIn issue(UUID user, UUID device, HttpServletResponse res) {
    var access = vault.token();
    var refresh = vault.token();
    sql.sql(
            "update devices set access_hash=?,access_until=now()+interval '10"
                + " minutes',last_active=now() where id=?")
        .params(vault.digest(access), device)
        .update();
    sql.sql("insert into refresh_tokens(digest,device_id) values(?,?)")
        .params(vault.digest(refresh), device)
        .update();
    write(res, "hd_access", access, 600);
    write(res, "hd_refresh", refresh, 2592000);
    return new SignedIn(profile(user), clock.instant().plusSeconds(600), device);
  }

  @Transactional(noRollbackFor = Failure.class)
  public SignedIn rotate(HttpServletRequest req, HttpServletResponse res) {
    var hash = vault.digest(cookie(req, "hd_refresh"));
    record Token(UUID device, UUID user, boolean used) {}
    var t =
        sql.sql(
                """
                select d.id,d.user_id,r.used_at is not null from refresh_tokens r join devices d on d.id=r.device_id
                where r.digest=? and not d.revoked and d.expires_at>now() for update of r,d
                """)
            .param(hash)
            .query(
                (rs, i) ->
                    new Token(
                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3)))
            .optional()
            .orElseThrow(Failure::auth);
    if (t.used()) {
      sql.sql("update devices set revoked=true where id=?").param(t.device()).update();
      audit(t.user(), "REFRESH_REUSE");
      clear(res);
      throw Failure.auth();
    }
    sql.sql("update refresh_tokens set used_at=now() where digest=?").param(hash).update();
    return issue(t.user(), t.device(), res);
  }

  SignedIn renew(Actor actor, HttpServletResponse response) {
    sql.sql("update refresh_tokens set used_at=now() where device_id=? and used_at is null")
        .param(actor.deviceId())
        .update();
    sql.sql("update devices set locked=false, authenticated_at=now() where id=?")
        .param(actor.deviceId())
        .update();
    return issue(actor.id(), actor.deviceId(), response);
  }
}
