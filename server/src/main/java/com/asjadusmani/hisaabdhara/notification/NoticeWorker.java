package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.shared.*;
import java.time.*;
import java.util.*;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NoticeWorker {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(NoticeWorker.class);
  final NoticeStore s;
  final Planner planner;
  final Alerts alerts;
  final TransactionTemplate tx;

  NoticeWorker(NoticeStore s, Planner planner, Alerts alerts, TransactionTemplate tx) {
    this.s = s;
    this.planner = planner;
    this.alerts = alerts;
    this.tx = tx;
  }

  record Route(UUID b, UUID job) {}

  record Send(UUID id, String address, Content content, String key) {}

  @Scheduled(cron = "${hd.reminders.plan:0 */15 * * * *}", zone = "Asia/Kolkata")
  @SchedulerLock(name = "notice-plan", lockAtLeastFor = "20s", lockAtMostFor = "12m")
  public void schedule() {
    if (!inWindow(s.clock.instant())) return;
    for (UUID b : s.db.sql("select business_id from notice_businesses").query(UUID.class).list()) {
      try {
        tx.executeWithoutResult(t -> alerts.daily(s.owner(b)));
        tx.executeWithoutResult(t -> planner.evaluate(s.owner(b)));
      } catch (RuntimeException e) {
        log.warn("Reminder planning failed for {} ({})", b, e.getClass().getSimpleName());
      }
    }
  }

  @Scheduled(
      fixedDelayString = "${hd.reminders.delay:3000}",
      initialDelayString = "${hd.reminders.delay:3000}")
  @SchedulerLock(name = "notice-worker", lockAtMostFor = "5m")
  public void dispatch() {
    var jobs =
        s.db
            .sql(
                "select business_id,job from notice_routes where ready<=? order by ready,job limit"
                    + " 20")
            .param(s.clock.instant().atOffset(ZoneOffset.UTC))
            .query((r, i) -> new Route(r.getObject(1, UUID.class), r.getObject(2, UUID.class)))
            .list();
    for (var route : jobs) process(route);
  }

  void process(Route route) {
    try {
      var send = tx.execute(t -> prepare(route));
      if (send != null) tx.executeWithoutResult(t -> deliver(route, send));
    } catch (RuntimeException ex) {
      log.warn("Reminder job {} interrupted ({})", route.job(), ex.getClass().getSimpleName());
      tx.executeWithoutResult(t -> recover(route));
    }
  }

  record Task(UUID id, String topic, int attempts) {}

  Task claim(Route r) {
    return s.db
        .sql(
            "select object_id,topic,attempts from outbox where business_id=? and id=? and topic in"
                + " ('notice.reminder','notice.owner') and completed_at is null and available_at<=?"
                + " for update skip locked")
        .params(r.b(), r.job(), s.clock.instant().atOffset(ZoneOffset.UTC))
        .query((v, i) -> new Task(v.getObject(1, UUID.class), v.getString(2), v.getInt(3)))
        .optional()
        .orElse(null);
  }

  void later(Route r, Instant time) {
    var at = time.atOffset(ZoneOffset.UTC);
    s.db
        .sql("update outbox set available_at=?,attempts=attempts+1 where business_id=? and id=?")
        .params(at, r.b(), r.job())
        .update();
    s.db
        .sql("update notice_routes set ready=? where business_id=? and job=?")
        .params(at, r.b(), r.job())
        .update();
  }

  void done(Route r) {
    s.db
        .sql("update outbox set completed_at=now() where business_id=? and id=?")
        .params(r.b(), r.job())
        .update();
    s.db
        .sql("delete from notice_routes where business_id=? and job=?")
        .params(r.b(), r.job())
        .update();
  }

  record Item(String state, Work work, int attempts) {}

  Item item(UUID b, UUID id) {
    return s.db
        .sql("select state,audience,attempts from messages where business_id=? and id=? for update")
        .params(b, id)
        .query(
            (v, i) -> new Item(v.getString(1), s.open(id, v.getString(2), Work.class), v.getInt(3)))
        .single();
  }

  void recover(Route r) {
    s.owner(r.b());
    var task = claim(r);
    if (task == null) return;
    if (task.topic().equals("notice.owner")) {
      alerts.status(r.b(), task.id(), "CHECK_CHANNEL");
      done(r);
      return;
    }
    var msg = item(r.b(), task.id());
    if (msg.state().equals("SENDING")) finish(r, task.id(), "UNKNOWN", "CHECK_PROVIDER");
    else if (task.attempts() >= 2) {
      if (msg.state().equals("QUEUED"))
        s.db
            .sql(
                "update messages set"
                    + " attempts=attempts+1,state='FAILED',reason='PREPARATION_FAILED',updated_at=now()"
                    + " where business_id=? and id=?")
            .params(r.b(), task.id())
            .update();
      done(r);
    } else later(r, s.clock.instant().plusSeconds(30));
  }

  Send finish(Route r, UUID id, String state, String reason) {
    s.db
        .sql("update messages set state=?,reason=?,updated_at=now() where business_id=? and id=?")
        .params(state, reason, r.b(), id)
        .update();
    done(r);
    return null;
  }

  Send prepare(Route r) {
    var b = r.b();
    var m = s.owner(b);
    var task = claim(r);
    if (task == null) return null;
    var now = s.clock.instant();
    if (!inWindow(now)) {
      later(r, window(now));
      return null;
    }
    var id = task.id();
    if (task.topic().equals("notice.owner")) {
      alerts.deliver(m, id);
      done(r);
      return null;
    }
    var item = item(b, id);
    if (item.state().equals("SENDING")) return finish(r, id, "UNKNOWN", "CHECK_PROVIDER");
    if (!item.state().equals("QUEUED")) {
      done(r);
      return null;
    }
    var w = item.work();
    var c = w.candidate();
    var p = s.person(m, c.accountId(), true);
    var policy = s.settings(b);
    if (w.rule() != null && policy.paused()) return finish(r, id, "CANCELLED", "PAUSED");
    if (p.balance() <= 0) return finish(r, id, "CANCELLED", "PAID");
    if (!planner.validRule(b, w, p)) return finish(r, id, "CANCELLED", "RULE_CHANGED");
    if (s.capped(b, c.accountId(), policy.daily())) return finish(r, id, "CANCELLED", "DAILY_CAP");
    if (!c.equals(planner.eligible(b, p, w.plan(), policy.daily(), false)))
      return finish(r, id, "CANCELLED", "REVIEW_CHANGED");
    if (c.mode() == Mode.RESEND && !s.mail.reserve(now))
      return finish(r, id, "CANCELLED", "FREE_LIMIT");
    var content = planner.templates.compose(m, p, c, w.plan().attachPdf(), false);
    s.db
        .sql(
            "update messages set"
                + " payload=?,attempts=attempts+1,state='SENDING',reserved_at=?,updated_at=now()"
                + " where business_id=? and id=?")
        .params(s.seal(id, content), now.atOffset(ZoneOffset.UTC), b, id)
        .update();
    if (c.mode() == Mode.SANDBOX) {
      var result = new LocalInbox().send(p.destination(c.channel()), content, id.toString());
      return finish(r, id, result.state(), result.reason());
    }
    // Commit a reservation before contacting an external service. A lost acknowledgement
    // leaves a durable SENDING row that must be reviewed rather than submitted again.
    later(r, now.plusSeconds(90));
    return new Send(
        id, p.destination(c.channel()), content, "reminder/" + id + "/" + (item.attempts() + 1));
  }

  void deliver(Route r, Send send) {
    UUID b = r.b();
    var m = s.owner(b);
    var item = item(b, send.id());
    if (!item.state().equals("SENDING")) return;
    Work w = item.work();
    var c = w.candidate();
    var p = s.person(m, c.accountId(), true);
    var policy = s.settings(b);
    if (!policy.inWindow()
        || w.rule() != null && policy.paused()
        || !planner.validRule(b, w, p)
        || !c.equals(planner.eligible(b, p, w.plan(), policy.daily() + 1, false))) {
      finish(r, send.id(), "CANCELLED", "REVIEW_CHANGED");
      return;
    }
    s.shares.throttle("live-email", b.toString(), 30);
    var result = s.mail.send(send.address(), send.content(), send.key());
    if (result.provider() != null) {
      s.db
          .sql("insert into delivery_routes values(?,?)")
          .params(s.vault.digest("resend/" + result.provider()), b)
          .update();
      s.db
          .sql("update messages set provider_id=? where business_id=? and id=?")
          .params(result.provider(), b, send.id())
          .update();
    }
    finish(r, send.id(), result.state(), result.reason());
  }
}
