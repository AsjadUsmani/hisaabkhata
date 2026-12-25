package com.asjadusmani.hisaabdhara.payment;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class PaymentWorker {
  private final Payments p;
  private final PaymentEvents events;
  private final PaymentGateway gateway;
  private final TransactionTemplate tx;
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(PaymentWorker.class);

  PaymentWorker(Payments p, PaymentEvents events, PaymentGateway gateway, TransactionTemplate tx) {
    this.p = p;
    this.events = events;
    this.gateway = gateway;
    this.tx = tx;
  }

  record Job(UUID id, String state, int recovered, int flagged) {}

  record Route(UUID b, UUID id) {}

  Job start(Member m, UUID key) {
    m.owner();
    var b = m.business();
    if (!p.sandbox || p.setup(b).endpoint() == null) throw Payments.conflict("SANDBOX_DISABLED");
    var id =
        p.once.run(m.user(), b, key, "reconcile", b, UUID.class, () -> schedule(b, m.membership()));
    return job(m, id);
  }

  private UUID schedule(UUID b, UUID member) {
    UUID id = UUID.randomUUID();
    p.db
        .sql(
            "insert into reconciliation_runs(business_id,id,requester,state)"
                + " values(?,?,?,'PENDING')")
        .params(b, id, member)
        .update();
    p.enqueue(b, "payment.reconcile", id);
    return id;
  }

  Job job(Member m, UUID id) {
    m.owner();
    return p.db
        .sql(
            "select state,recovered,flagged from reconciliation_runs where business_id=? and id=?"
                + " and (requester is null or requester=?)")
        .params(m.business(), id, m.membership())
        .query((r, i) -> new Job(id, r.getString(1), r.getInt(2), r.getInt(3)))
        .optional()
        .orElseThrow(Failure::hidden);
  }

  @Scheduled(cron = "0 15 2 * * *", zone = "Asia/Kolkata")
  @SchedulerLock(name = "payments-daily", lockAtLeastFor = "1m")
  public void daily() {
    if (!p.sandbox) return;
    for (UUID b : p.db.sql("select business_id from gateway_routes").query(UUID.class).list()) {
      try {
        tx.executeWithoutResult(
            s -> {
              p.owner(b);
              schedule(b, null);
            });
      } catch (RuntimeException ex) {
        log.warn("Reconciliation scheduling failed for {}", b);
      }
    }
  }

  @Scheduled(fixedDelay = 1000)
  @SchedulerLock(name = "payments-dispatch")
  public void dispatch() {
    if (!p.sandbox) return;
    var jobs =
        p.db
            .sql(
                "select business_id,object_id from payment_routes where due_at<=now() order by"
                    + " due_at limit 20")
            .query((r, i) -> new Route(r.getObject(1, UUID.class), r.getObject(2, UUID.class)))
            .list();
    for (var task : jobs) {
      try {
        tx.executeWithoutResult(s -> run(task.b(), task.id()));
      } catch (RuntimeException ex) {
        log.warn("Payment work {} failed ({})", task.id(), ex.getClass().getSimpleName());
        tx.executeWithoutResult(s -> retry(task.b(), task.id()));
      }
    }
  }

  private void retry(UUID b, UUID id) {
    p.db.sql("select set_config('hd.business',?,true)").param(b.toString()).query().singleRow();
    var count =
        p.db
            .sql(
                "update outbox set attempts=attempts+1 where business_id=? and object_id=? and"
                    + " completed_at is null returning attempts")
            .params(b, id)
            .query(Integer.class)
            .optional();
    if (count.isEmpty()) return;
    if (count.get() >= 5) {
      p.db
          .sql(
              "update reconciliation_runs set state='FAILED',finished_at=now() where business_id=?"
                  + " and id=?")
          .params(b, id)
          .update();
      // Keep the transfer in the independent provider history for the next reconciliation.
      p.db
          .sql("delete from payment_routes where business_id=? and object_id=?")
          .params(b, id)
          .update();
    } else
      p.db
          .sql(
              "update payment_routes set due_at=now()+interval '5 seconds' * ? where business_id=?"
                  + " and object_id=?")
          .params(count.get(), b, id)
          .update();
  }

  private void run(UUID b, UUID id) {
    var owner = p.owner(b);
    var topic =
        p.db
            .sql(
                "select topic from outbox where business_id=? and object_id=? and completed_at is"
                    + " null and topic in ('payment.reconcile','sandbox.transfer') for update skip"
                    + " locked")
            .params(b, id)
            .query(String.class)
            .optional();
    if (topic.isEmpty()) return;
    UUID endpoint = p.setup(b).endpoint();
    if (topic.get().equals("sandbox.transfer")) {
      var raw =
          p.db
              .sql("select payload from sandbox_transfers where business_id=? and id=?")
              .params(b, id)
              .query(String.class)
              .single();
      events.receive(
          endpoint,
          gateway.deliver(
              endpoint, p.vault.open("transfer/" + id, raw).getBytes(StandardCharsets.UTF_8)));
    } else {
      var missing = gateway.missing(b, 100);
      for (byte[] raw : missing) events.receive(endpoint, gateway.deliver(endpoint, raw));
      if (missing.size() == 100) {
        p.db
            .sql(
                "update reconciliation_runs set recovered=recovered+100 where business_id=? and"
                    + " id=?")
            .params(b, id)
            .update();
        return;
      }
      int flagged =
          p.db
              .sql(
                  """
                  select count(*) from payment_events e where e.business_id=? and (outcome='REVIEW' or
                  (outcome in ('CREDITED','REFUNDED') and not exists(select 1 from sandbox_transfers t where t.business_id=e.business_id and t.id=e.id)))
                  """)
              .param(b)
              .query(Integer.class)
              .single();
      p.db
          .sql(
              "update reconciliation_runs set"
                  + " recovered=recovered+?,flagged=?,state='DONE',finished_at=now() where"
                  + " business_id=? and id=?")
          .params(missing.size(), flagged, b, id)
          .update();
      p.scope.audit(owner, "PAYMENTS_RECONCILED", id);
    }
    p.db
        .sql("update outbox set completed_at=now() where business_id=? and object_id=?")
        .params(b, id)
        .update();
    p.db
        .sql("delete from payment_routes where business_id=? and object_id=?")
        .params(b, id)
        .update();
  }
}
