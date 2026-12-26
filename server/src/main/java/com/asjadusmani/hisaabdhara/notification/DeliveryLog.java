package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class DeliveryLog {
  final NoticeStore s;
  final Planner planner;

  DeliveryLog(NoticeStore s, Planner planner) {
    this.s = s;
    this.planner = planner;
  }

  Page<Message> messages(Member m, UUID account, UUID cursor, int n) {
    UUID b = m.business();
    return page(
        s.db
            .sql(
                """
                select t.*,c.display_name from messages t join accounts a on a.business_id=t.business_id and a.id=t.account_id
                join customers c on c.business_id=a.business_id and c.id=a.customer_id
                where t.business_id=? and (?::uuid is null or t.account_id=?) and (?::uuid is null or (t.created_at,t.id)<(select created_at,id from messages where business_id=? and id=?))
                order by t.created_at desc,t.id desc limit ?
                """)
            .params(b, account, account, cursor, b, cursor, limit(n) + 1)
            .query(
                (r, i) ->
                    new Message(
                        r.getObject("id", UUID.class),
                        r.getObject("account_id", UUID.class),
                        r.getString("display_name"),
                        Channel.valueOf(r.getString("channel")),
                        r.getString("state"),
                        r.getString("reason"),
                        r.getString("estimated"),
                        r.getTimestamp("created_at").toInstant(),
                        r.getInt("attempts"),
                        r.getString("payload") != null && "SIMULATED".equals(r.getString("state"))))
            .list(),
        n,
        Message::id);
  }

  Page<History> events(UUID b, UUID id, UUID cursor, int n) {
    return page(
        s.db
            .sql(
                """
                select * from message_events where business_id=? and message_id=? and (?::uuid is null or (created_at,id)<(select created_at,id from message_events where business_id=? and id=?)) order by created_at desc,id desc limit ?
                """)
            .params(b, id, cursor, b, cursor, limit(n) + 1)
            .query(
                (r, i) ->
                    new History(
                        r.getObject("id", UUID.class),
                        r.getString("state"),
                        r.getString("reason"),
                        r.getTimestamp("created_at").toInstant()))
            .list(),
        n,
        History::id);
  }

  Content inbox(UUID b, UUID id) {
    if (!s.sandbox) throw Failure.hidden();
    String encrypted =
        s.db
            .sql("select payload from messages where business_id=? and id=? and state='SIMULATED'")
            .params(b, id)
            .query(String.class)
            .optional()
            .orElseThrow(Failure::hidden);
    return s.open(id, encrypted, Content.class);
  }

  Ack retry(Member m, UUID id) {
    UUID b = m.business();
    s.shares.throttle("retry", b.toString(), 20);
    int done =
        s.db
            .sql(
                "update messages set state='QUEUED',reason=null,reserved_at=null,updated_at=now()"
                    + " where business_id=? and id=? and state='FAILED' and provider_id is null and"
                    + " attempts<3")
            .params(b, id)
            .update();
    if (done != 1) throw conflict("RETRY_UNSAFE");
    s.enqueue(b, id, window(s.clock.instant()));
    s.scope.audit(m, "REMINDER_RETRIED", id);
    return new Ack("QUEUED");
  }

  Chat prepare(Member m, UUID account) {
    UUID b = m.business();
    s.shares.throttle("chat", b.toString(), 20);
    var policy = s.settings(b);
    if (!policy.inWindow()) throw conflict("QUIET_HOURS");
    var p = s.person(m, account, true);
    var plan = new Plan(account, null, "1", List.of(Channel.WHATSAPP), false);
    var c = planner.eligible(b, p, plan, policy.daily(), true);
    if (c == null) throw conflict("REMINDER_BLOCKED");
    UUID id = UUID.randomUUID();
    var statement = planner.templates.statements.issue(m, account, p.sequence(), false);
    String text =
        Templates.render(
            Templates.base(c.language()), p, s.business(b).name(), statement.url(), c.language());
    String url =
        "https://wa.me/"
            + p.destination(Channel.WHATSAPP).substring(1)
            + "?text="
            + URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    s.db
        .sql(
            "insert into"
                + " messages(business_id,id,account_id,occurrence,channel,audience,recipient,state,reserved_at)"
                + " values(?,?,?,?,'WHATSAPP',?,?,'READY',?)")
        .params(
            b,
            id,
            account,
            "chat/" + id,
            s.seal(id, new Work(plan, c, null, 0, null)),
            c.hash(),
            s.clock.instant().atOffset(ZoneOffset.UTC))
        .update();
    s.scope.audit(m, "CHAT_PREPARED", id);
    return new Chat(id, url);
  }

  // Idempotency can replay a previous URL. Recheck the current permission, amount,
  // and handoff lifetime before returning the link, including on an identical retry.
  Chat activeChat(Member m, UUID account, Chat chat) {
    var p = s.person(m, account, true);
    var value =
        s.db
            .sql(
                "select audience from messages where business_id=? and account_id=? and id=? and"
                    + " state='READY' and created_at>now()-interval '5 minutes'")
            .params(m.business(), account, chat.id())
            .query(String.class)
            .optional()
            .orElseThrow(() -> conflict("PREVIEW_STALE"));
    var work = s.open(chat.id(), value, Work.class);
    var policy = s.settings(m.business());
    if (!policy.inWindow()
        || !work.candidate()
            .equals(planner.eligible(m.business(), p, work.plan(), policy.daily() + 1, true)))
      throw conflict("REMINDER_BLOCKED");
    return chat;
  }

  Ack opened(Member m, UUID id) {
    if (s.db
            .sql(
                "update messages set state='OPENED',updated_at=now() where business_id=? and id=?"
                    + " and state='READY' and created_at>now()-interval '5 minutes'")
            .params(m.business(), id)
            .update()
        != 1) throw conflict("PREVIEW_STALE");
    s.scope.audit(m, "CHAT_OPENED", id);
    return new Ack("OPENED");
  }

  static int rank(String state) {
    return switch (state) {
      case "SENT" -> 1;
      case "DELIVERED" -> 2;
      case "READ" -> 3;
      case "BOUNCED" -> 4;
      default -> 0;
    };
  }

  Ack callback(String id, String timestamp, String signature, byte[] raw) {
    s.mail.verify(id, timestamp, signature, raw, s.clock.instant());
    var data = s.json.readTree(raw);
    String provider = data.path("data").path("email_id").asString("");
    String state =
        switch (data.path("type").asString("")) {
          case "email.sent" -> "SENT";
          case "email.delivered" -> "DELIVERED";
          case "email.failed", "email.bounced", "email.complained" -> "BOUNCED";
          default -> "IGNORED";
        };
    if (state.equals("IGNORED")) return new Ack(state);
    UUID b =
        s.db
            .sql("select business_id from delivery_routes where digest=?")
            .param(s.vault.digest("resend/" + provider))
            .query(UUID.class)
            .optional()
            .orElseThrow(() -> new Failure(503, "AWAITING_RECEIPT"));
    s.owner(b);
    var row =
        s.db
            .sql(
                "select id,state,account_id from messages where business_id=? and provider_id=? for"
                    + " update")
            .params(b, provider)
            .query()
            .listOfRows();
    if (row.isEmpty()) return new Ack("OWNER_RECEIPT");
    var receipt = row.getFirst();
    UUID msg = (UUID) receipt.get("id");
    if (s.db
            .sql(
                "insert into message_events(business_id,message_id,source_id,state) values(?,?,?,?)"
                    + " on conflict do nothing")
            .params(b, msg, id, state)
            .update()
        == 0) return new Ack("DUPLICATE");
    if (rank(state) > rank((String) receipt.get("state")))
      s.db
          .sql("update messages set state=?,updated_at=now() where business_id=? and id=?")
          .params(state, b, msg)
          .update();
    if (state.equals("BOUNCED"))
      s.decide(
          s.owner(b),
          (UUID) receipt.get("account_id"),
          new Decision(Channel.EMAIL, false, "Email provider suppression", "en"),
          true);
    return new Ack("RECORDED");
  }
}
