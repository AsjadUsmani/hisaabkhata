package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.ledger.PeriodFilter;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class ShareAccess {
  public record Link(
      UUID business,
      UUID id,
      UUID account,
      PeriodFilter range,
      long ceiling,
      boolean pdf,
      boolean dispute,
      boolean payment,
      Instant expires,
      boolean supplier) {}

  record Session(UUID linkId, Instant expiresAt, boolean allowPdf, boolean allowDispute) {}

  private final ReportAccess access;
  private final Vault vault;
  private final JdbcClient db;
  private final Clock clock;
  private final StringRedisTemplate redis;
  private final boolean secure;

  ShareAccess(
      ReportAccess access,
      Vault vault,
      JdbcClient db,
      Clock clock,
      StringRedisTemplate redis,
      @Value("${hd.origin}") String origin) {
    this.access = access;
    this.vault = vault;
    this.db = db;
    this.clock = clock;
    this.redis = redis;
    secure = origin.startsWith("https://");
  }

  public void throttle(String channel, String value, int cap) {
    String key =
        "statement:"
            + channel
            + ":"
            + vault.digest(value)
            + ":"
            + clock.instant().getEpochSecond() / 60;
    var n = redis.opsForValue().increment(key);
    redis.expire(key, Duration.ofMinutes(2));
    if (n == null || n > cap) throw new Failure(429, "RATE_LIMITED");
  }

  private void route(String digest, boolean session) {
    db.sql("select set_config('hd.capability',?,true)").param(digest).query().singleRow();
    UUID tenant =
        db.sql(
                session
                    ? "select business_id from share_sessions where digest=? and expires_at>now()"
                    : "select business_id from share_links where token_digest=? and revoked_at is"
                        + " null and expires_at>now()")
            .param(digest)
            .query(UUID.class)
            .optional()
            .orElseThrow(Failure::hidden);
    db.sql("select set_config('hd.capability','',true)").query().singleRow();
    access.bind(tenant);
  }

  Session exchange(String token, UUID key, HttpServletRequest req, HttpServletResponse res) {
    throttle("exchange", req.getRemoteAddr(), 30);
    String digest = vault.digest("link/" + token);
    route(digest, false);
    var session =
        db.sql(
                "select business_id,id,expires_at from share_links where"
                    + " business_id=current_business() and token_digest=? and revoked_at is null"
                    + " and expires_at>now() for share")
            .param(digest)
            .query((r, i) -> new UUID[] {r.getObject(1, UUID.class), r.getObject(2, UUID.class)})
            .optional()
            .orElseThrow(Failure::hidden);
    String secret = vault.digest("public-session/" + token + "/" + key);
    String hash = vault.digest("session/" + secret);
    db.sql(
            "insert into share_sessions (business_id,id,link_id,digest,expires_at) values"
                + " (?,?,?,?,now()+interval '15 minutes') on conflict(digest) do nothing")
        .params(session[0], UUID.randomUUID(), session[1], hash)
        .update();
    var link = check(hash, session[1]);
    res.addHeader(
        "Set-Cookie",
        ResponseCookie.from("hd_statement", secret)
            .httpOnly(true)
            .secure(secure)
            .sameSite("Strict")
            .path("/api/v1/public")
            .maxAge(Duration.ofMinutes(15))
            .build()
            .toString());
    return new Session(link.id(), link.expires(), link.pdf(), link.dispute());
  }

  private Link check(String digest, UUID linkId) {
    return db.sql(
            """
            select l.*,least(l.expires_at,s.expires_at) as deadline,a.kind from share_sessions s
            join share_links l on (l.business_id,l.id)=(s.business_id,s.link_id)
            join accounts a on (a.business_id,a.id)=(l.business_id,l.account_id)
            where s.business_id=current_business() and s.digest=? and l.id=? and l.revoked_at is null
            and s.expires_at>now() and l.expires_at>now() for share of l
            """)
        .params(digest, linkId)
        .query(
            (r, i) ->
                new Link(
                    r.getObject("business_id", UUID.class),
                    linkId,
                    r.getObject("account_id", UUID.class),
                    new PeriodFilter(
                        r.getObject("from_date", LocalDate.class),
                        r.getObject("to_date", LocalDate.class)),
                    r.getLong("ceiling"),
                    r.getBoolean("allow_pdf"),
                    r.getBoolean("allow_dispute"),
                    r.getBoolean("allow_payment"),
                    r.getTimestamp("deadline").toInstant(),
                    "SUPPLIER".equals(r.getString("kind"))))
        .optional()
        .orElseThrow(Failure::hidden);
  }

  public Link require(HttpServletRequest req) {
    throttle("read", req.getRemoteAddr(), 180);
    var cookies = req.getCookies();
    if (cookies == null) throw Failure.hidden();
    String secret =
        Arrays.stream(cookies)
            .filter(c -> c.getName().equals("hd_statement"))
            .map(Cookie::getValue)
            .findFirst()
            .orElseThrow(Failure::hidden);
    String hash = vault.digest("session/" + secret);
    UUID expected;
    try {
      expected = UUID.fromString(Objects.toString(req.getHeader("X-Statement"), ""));
    } catch (IllegalArgumentException e) {
      throw Failure.hidden();
    }
    route(hash, true);
    return check(hash, expected);
  }
}
