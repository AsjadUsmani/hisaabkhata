package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Alerts {
  final NoticeStore s;
  final PushSender push;

  Alerts(NoticeStore s, PushSender push) {
    this.s = s;
    this.push = push;
  }

  void daily(Member m) {
    UUID b = m.business();
    var day = LocalDate.now(s.clock);
    var stats =
        s.db
            .sql(
                """
                select count(*) filter(where a.oldest_due=?) as today,count(*) filter(where a.oldest_due=?) as late,
                count(*) as total,coalesce(sum(a.balance),0)::text as amount
                from accounts a join customers c on c.business_id=a.business_id and c.id=a.customer_id
                where a.business_id=? and not c.archived and a.kind='CUSTOMER' and a.balance>0
                """)
            .params(day, day.minusDays(1), b)
            .query()
            .singleRow();
    for (var k : List.of(Kind.DUE, Kind.OVERDUE, Kind.SUMMARY)) {
      String detail =
          switch (k) {
            case DUE -> stats.get("today") + " accounts due today";
            case OVERDUE -> stats.get("late") + " accounts newly overdue";
            default ->
                stats.get("total")
                    + " accounts outstanding · ₹"
                    + new java.math.BigDecimal(stats.get("amount").toString())
                        .movePointLeft(2)
                        .toPlainString()
                    + " due";
          };
      if (k != Kind.SUMMARY && detail.startsWith("0 ")) continue;
      s.db
          .sql("select owner_notice(?,?,?,?)")
          .params(b, k.name(), day.toString(), detail)
          .query()
          .singleRow();
    }
  }

  Page<Notice> inbox(Member m, UUID cursor, int limit) {
    m.owner();
    UUID b = m.business();
    var rows =
        s.db
            .sql(
                "select * from notifications where business_id=? and (?::uuid is null or"
                    + " (created_at,id)<(select created_at,id from notifications where"
                    + " business_id=? and id=?)) order by created_at desc,id desc limit ?")
            .params(b, cursor, b, cursor, limit(limit) + 1)
            .query(
                (r, i) ->
                    new Notice(
                        r.getObject("id", UUID.class),
                        Kind.valueOf(r.getString("kind")),
                        r.getString("detail"),
                        r.getBoolean("seen"),
                        r.getTimestamp("created_at").toInstant(),
                        r.getString("external")))
            .list();
    return page(rows, limit, Notice::id);
  }

  Ack read(Member m, UUID id) {
    m.owner();
    if (s.db
            .sql("update notifications set seen=true where business_id=? and id=?")
            .params(m.business(), id)
            .update()
        != 1) throw Failure.hidden();
    return new Ack("READ");
  }

  Optional<String> email(Member m) {
    return s.db
        .sql("select contact from users where id=? and method='EMAIL'")
        .param(m.user())
        .query(String.class)
        .optional()
        .map(value -> s.vault.open(m.user().toString(), value));
  }

  PrefView prefs(Member m) {
    m.owner();
    boolean canMail =
        email(m).isPresent() && s.channel(m.business(), Channel.EMAIL).mode() != Mode.OFF;
    boolean canWa = s.sandbox && s.channel(m.business(), Channel.WHATSAPP).mode() == Mode.SANDBOX;
    return s.db
        .sql("select config,version from notice_preferences where business_id=? and member=?")
        .params(m.business(), m.membership())
        .query(
            (r, i) ->
                new PrefView(
                    s.json.readValue(r.getString(1), Preferences.class),
                    r.getLong(2),
                    push.key(),
                    canMail,
                    canWa))
        .optional()
        .orElse(
            new PrefView(
                new Preferences(Set.of(), Set.of(), Set.of(), Set.of()),
                0,
                push.key(),
                canMail,
                canWa));
  }

  PrefView save(Member m, Preferences p, String tag) {
    m.owner();
    s.lock(m.business());
    var view = prefs(m);
    version(tag, view.version());
    if (!p.email().isEmpty() && !view.emailAvailable()
        || !p.whatsapp().isEmpty() && !view.whatsappAvailable()
        || !p.push().isEmpty() && push.key() == null) throw conflict("CHANNEL_UNAVAILABLE");
    s.db
        .sql(
            "insert into notice_preferences values(?,?,?,1) on conflict(business_id,member) do"
                + " update set config=excluded.config,version=notice_preferences.version+1")
        .params(m.business(), m.membership(), s.json.writeValueAsString(p))
        .update();
    s.scope.audit(m, "ALERT_PREFERENCES", m.membership());
    return prefs(m);
  }

  Ack subscribe(Member m, Subscription input) {
    m.owner();
    var b = m.business();
    String address = PushSender.endpoint(input.endpoint()).toString();
    String hash = s.vault.digest("push/" + address);
    s.lock(b);
    s.db
        .sql("delete from push_subscriptions where business_id=? and member=? and hash=?")
        .params(b, m.membership(), hash)
        .update();
    if (input.enabled()) {
      if (push.key() == null) throw conflict("CHANNEL_UNAVAILABLE");
      if (s.db
              .sql("select count(*) from push_subscriptions where business_id=? and member=?")
              .params(b, m.membership())
              .query(Integer.class)
              .single()
          >= 5) throw conflict("DEVICE_LIMIT");
      s.db
          .sql("insert into push_subscriptions values(?,?,?,?)")
          .params(b, m.membership(), hash, s.vault.seal("push/" + b + "/" + hash, address))
          .update();
    }
    s.scope.audit(m, "PUSH_UPDATED", m.membership());
    return new Ack(input.enabled() ? "SUBSCRIBED" : "REMOVED");
  }

  void status(UUID b, UUID id, String value) {
    s.db
        .sql("update notifications set external=? where business_id=? and id=?")
        .params(value, b, id)
        .update();
  }

  void deliver(Member m, UUID id) {
    UUID b = m.business();
    var row =
        s.db
            .sql("select kind,detail from notifications where business_id=? and id=? for update")
            .params(b, id)
            .query()
            .singleRow();
    Kind kind = Kind.valueOf((String) row.get("kind"));
    var config = prefs(m);
    var p = config.settings();
    if (p.muted().contains(kind)) return;
    var results = new ArrayList<String>();
    if (p.push().contains(kind) && push.key() != null) {
      var endpoints =
          s.db
              .sql("select hash,endpoint from push_subscriptions where business_id=? and member=?")
              .params(b, m.membership())
              .query()
              .listOfRows();
      if (endpoints.isEmpty()) results.add("No push device");
      for (var entry : endpoints) {
        String hash = (String) entry.get("hash");
        int code =
            push.signal(s.vault.open("push/" + b + "/" + hash, (String) entry.get("endpoint")));
        if (code == 404 || code == 410)
          s.db
              .sql("delete from push_subscriptions where business_id=? and member=? and hash=?")
              .params(b, m.membership(), hash)
              .update();
        results.add(code / 100 == 2 ? "Push accepted" : "Check push device");
      }
    }
    String text = "Hisaabdhara · " + s.business(b).name() + " · " + row.get("detail");
    var content =
        new Content(
            "Hisaabdhara account update",
            text,
            "<p>" + org.springframework.web.util.HtmlUtils.htmlEscape(text) + "</p>",
            null,
            null,
            null);
    if (p.email().contains(kind) && config.emailAvailable()) {
      var mode = s.channel(b, Channel.EMAIL).mode();
      if (mode == Mode.RESEND && s.mail.reserve(s.clock.instant())) {
        var result = s.mail.send(email(m).orElseThrow(), content, "owner/" + id);
        if (result.provider() != null)
          s.db
              .sql("insert into delivery_routes values(?,?) on conflict do nothing")
              .params(s.vault.digest("resend/" + result.provider()), b)
              .update();
        results.add("Email " + result.state());
      } else results.add(mode == Mode.SANDBOX ? "Email preview only" : "Email held");
    }
    if (p.whatsapp().contains(kind) && config.whatsappAvailable())
      results.add("WhatsApp preview only");
    if (!results.isEmpty()) status(b, id, String.join(" · ", results));
  }
}
