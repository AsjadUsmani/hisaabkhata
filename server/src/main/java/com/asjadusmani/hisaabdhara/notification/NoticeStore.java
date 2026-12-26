package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.ledger.Journal.ZONE;
import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Businesses;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.report.ShareAccess;
import com.asjadusmani.hisaabdhara.shared.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.*;

@Service
class NoticeStore {
  final JdbcClient db;
  final Scope scope;
  final Once once;
  final Vault vault;
  final Clock clock;
  final ObjectMapper json;
  final ShareAccess shares;
  final Book book;
  final boolean sandbox;
  final Mailer mail;

  NoticeStore(
      JdbcClient db,
      Scope scope,
      Once once,
      Vault vault,
      Clock clock,
      ObjectMapper json,
      ShareAccess shares,
      Book book,
      Mailer mail,
      @Value("${hd.sandbox:false}") boolean sandbox) {
    this.db = db;
    this.scope = scope;
    this.once = once;
    this.vault = vault;
    this.clock = clock;
    this.json = json;
    this.shares = shares;
    this.book = book;
    this.mail = mail;
    this.sandbox = sandbox;
  }

  Member owner(UUID b) {
    db.sql("select set_config('hd.business',?,true)").param(b.toString()).query().singleRow();
    UUID user =
        db.sql("select user_id from memberships where business_id=? and active and role='OWNER'")
            .param(b)
            .query(UUID.class)
            .optional()
            .orElseThrow(Failure::hidden);
    var actor = scope.require(new Actor(user, null, false), b);
    actor.owner();
    return actor;
  }

  Member member(Actor actor, UUID business) {
    var m = scope.require(actor, business);
    m.manage();
    return m;
  }

  String seal(UUID id, Object value) {
    return vault.seal("notice/" + id, json.writeValueAsString(value));
  }

  <T> T open(UUID id, String encrypted, Class<T> type) {
    return json.readValue(vault.open("notice/" + id, encrypted), type);
  }

  void lock(UUID b) {
    db.sql("select id from businesses where id=? for update").param(b).query().singleRow();
  }

  Settings settings(UUID b) {
    var now = clock.instant();
    return db.sql("select * from reminder_settings where business_id=?")
        .param(b)
        .query(
            (r, i) ->
                new Settings(
                    r.getBoolean("paused"),
                    r.getInt("daily"),
                    r.getLong("version"),
                    window(now),
                    inWindow(now)))
        .optional()
        .orElse(new Settings(true, 1, 0, window(now), inWindow(now)));
  }

  Settings save(Member m, Policy p, String tag) {
    m.owner();
    UUID b = m.business();
    lock(b);
    version(tag, settings(b).version());
    db.sql(
            "insert into reminder_settings(business_id,paused,daily,version) values(?,?,?,1) on"
                + " conflict(business_id) do update set"
                + " paused=excluded.paused,daily=excluded.daily,version=reminder_settings.version+1")
        .params(b, p.paused(), p.daily())
        .update();
    scope.audit(m, "AUTOMATION_UPDATED", b);
    return settings(b);
  }

  ChannelSetting channel(UUID b, Channel c) {
    long rate =
        db.sql(
                "select rate from channel_rates where business_id=? and channel=? and"
                    + " effective<=now() order by effective desc limit 1")
            .params(b, c.name())
            .query(Long.class)
            .optional()
            .orElse(0L);
    boolean live = c == Channel.EMAIL && mail.available();
    return db.sql("select mode,version from notice_channels where business_id=? and channel=?")
        .params(b, c.name())
        .query(
            (r, i) ->
                new ChannelSetting(
                    c, Mode.valueOf(r.getString(1)), r.getLong(2), live, sandbox, "" + rate))
        .optional()
        .orElse(
            new ChannelSetting(c, sandbox ? Mode.SANDBOX : Mode.OFF, 0, live, sandbox, "" + rate));
  }

  ChannelSetting configure(Member m, Channel c, Change input, String tag) {
    m.owner();
    var b = m.business();
    lock(b);
    var setting = channel(b, c);
    version(tag, setting.version());
    if (input.mode() == Mode.RESEND && !setting.liveAvailable()
        || input.mode() == Mode.SANDBOX && !sandbox) throw conflict("CHANNEL_UNAVAILABLE");
    db.sql(
            "insert into notice_channels values(?,?,?,1) on conflict(business_id,channel) do update"
                + " set mode=excluded.mode,version=notice_channels.version+1")
        .params(b, c.name(), input.mode().name())
        .update();
    scope.audit(m, "CHANNEL_CONFIGURED", b);
    return channel(b, c);
  }

  ChannelSetting price(Member m, Rate rate) {
    m.owner();
    UUID id = UUID.randomUUID();
    long value = Paise.of(rate.ratePaise(), false);
    if (value > 1000000 || rate.channel() == Channel.EMAIL && value != 0) throw invalid();
    db.sql("insert into channel_rates(business_id,id,channel,rate) values(?,?,?,?)")
        .params(m.business(), id, rate.channel().name(), value)
        .update();
    scope.audit(m, "CHANNEL_RATE_SET", id);
    return channel(m.business(), rate.channel());
  }

  Spend usage(Member m) {
    m.owner();
    var items = new ArrayList<Usage>();
    for (var c : Channel.values())
      items.add(
          db.sql(
                  """
                  select count(*) filter(where state='SIMULATED'), count(*) filter(where state in ('ACCEPTED','SENT','DELIVERED','READ','BOUNCED')),
                  coalesce(sum(estimated) filter(where state not in ('CANCELLED','OPTED_OUT','FAILED')),0)::text from messages where business_id=? and channel=?
                  """)
              .params(m.business(), c.name())
              .query((r, i) -> new Usage(c, r.getLong(1), r.getLong(2), r.getString(3), "0"))
              .single());
    return new Spend(items);
  }

  record Person(Book.Account account, long sequence, JsonNode profile) {
    String destination(Channel c) {
      return profile.path(c == Channel.EMAIL ? "email" : "mobile").asString("").strip();
    }

    boolean enabled() {
      return !account.archived() && profile.path("remindersAllowed").asBoolean(true);
    }

    long balance() {
      return Long.parseLong(account.balance().signedPaise());
    }
  }

  Person person(Member m, UUID account, boolean lock) {
    var row = book.find(m, account, lock);
    var a = row.account();
    if (a.settings().kind() != Book.Kind.CUSTOMER) throw Failure.hidden();
    String profile =
        db.sql(
                "select profile from customers where business_id=? and id=?"
                    + (lock ? " for share" : ""))
            .params(m.business(), a.customerId())
            .query(String.class)
            .single();
    return new Person(
        a, row.sequence(), json.readTree(vault.open(m.business() + "/" + a.customerId(), profile)));
  }

  Businesses.Profile business(UUID b) {
    return json.readValue(
        vault.open(
            "business:" + b,
            db.sql("select profile from businesses where id=?")
                .param(b)
                .query(String.class)
                .single()),
        Businesses.Profile.class);
  }

  String digest(UUID b, Person p, Channel c) {
    return vault.digest(b + "/" + c + "/" + p.destination(c).toLowerCase(Locale.ROOT));
  }

  record Permission(String language, boolean granted, String recipient) {}

  Optional<Permission> consent(UUID b, Person p, Channel c) {
    return db.sql(
            "select language,granted,recipient from consents where business_id=? and account_id=?"
                + " and channel=? order by created_at desc,id desc limit 1")
        .params(b, p.account().id(), c.name())
        .query((r, i) -> new Permission(r.getString(1), r.getBoolean(2), r.getString(3)))
        .optional()
        .filter(x -> x.granted() && x.recipient().equals(digest(b, p, c)));
  }

  Ack decide(Member m, UUID account, Decision input, boolean external) {
    UUID b = m.business(), id = UUID.randomUUID();
    var p = person(m, account, true);
    if (input.granted() && (external || !p.enabled() || p.destination(input.channel()).isEmpty()))
      throw conflict("CONTACT_REQUIRED");
    db.sql(
            "insert into"
                + " consents(business_id,id,account_id,channel,granted,recipient,language,evidence,actor)"
                + " values(?,?,?,?,?,?,?,?,?)")
        .params(
            b,
            id,
            account,
            input.channel().name(),
            input.granted(),
            digest(b, p, input.channel()),
            input.language(),
            seal(id, input.evidence()),
            external ? null : m.membership())
        .update();
    if (!input.granted())
      db.sql(
              "update messages set state='OPTED_OUT',reason='CONSENT_WITHDRAWN',updated_at=now()"
                  + " where business_id=? and account_id=? and state in"
                  + " ('QUEUED','READY','FAILED')")
          .params(b, account)
          .update();
    scope.audit(
        m,
        external ? "CUSTOMER_OPT_OUT" : input.granted() ? "REMINDER_CONSENT" : "REMINDER_OPT_OUT",
        id);
    return new Ack(input.granted() ? "GRANTED" : "OPTED_OUT");
  }

  Page<Consent> history(Member m, UUID account, UUID cursor, int n) {
    var p = person(m, account, false);
    var b = m.business();
    var rows =
        db.sql(
                """
                select *,id=(select t.id from consents t where t.business_id=c.business_id and t.account_id=c.account_id and t.channel=c.channel order by created_at desc,id desc limit 1) as latest
                from consents c where business_id=? and account_id=? and (?::uuid is null or (created_at,id)<(select created_at,id from consents where business_id=? and id=?))
                order by created_at desc,id desc limit ?
                """)
            .params(b, account, cursor, b, cursor, limit(n) + 1)
            .query(
                (r, i) -> {
                  var channel = Channel.valueOf(r.getString("channel"));
                  var id = r.getObject("id", UUID.class);
                  return new Consent(
                      id,
                      channel,
                      r.getBoolean("granted"),
                      r.getBoolean("latest")
                          && digest(b, p, channel).equals(r.getString("recipient")),
                      r.getString("language"),
                      open(id, r.getString("evidence"), String.class),
                      r.getTimestamp("created_at").toInstant());
                })
            .list();
    return page(rows, n, Consent::id);
  }

  boolean capped(UUID b, UUID account, int max) {
    return db.sql(
                "select count(*) from messages where business_id=? and account_id=? and"
                    + " reserved_at>=? and state not in ('FAILED','CANCELLED','OPTED_OUT')")
            .params(b, account, LocalDate.now(clock).atStartOfDay(ZONE).toOffsetDateTime())
            .query(Long.class)
            .single()
        >= max;
  }

  void enqueue(UUID b, UUID id, Instant when) {
    db.sql("select queue_notice(?,'notice.reminder',?,?)")
        .params(b, id, when.atOffset(ZoneOffset.UTC))
        .query()
        .singleRow();
  }
}
