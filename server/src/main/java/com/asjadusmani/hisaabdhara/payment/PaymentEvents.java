package com.asjadusmani.hisaabdhara.payment;

import static com.asjadusmani.hisaabdhara.payment.PaymentGateway.*;
import static com.asjadusmani.hisaabdhara.payment.Payments.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.ledger.Journal;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
class PaymentEvents {
  private final Payments p;
  private final PaymentGateway gateway;

  PaymentEvents(Payments p, PaymentGateway gateway) {
    this.p = p;
    this.gateway = gateway;
  }

  enum Outcome {
    SUCCESS,
    FAILED,
    MISSED
  }

  record Attempt(@NotBlank String token, @NotBlank String amountPaise, @NotNull Outcome outcome) {}

  record Ticket(@NotBlank @Size(max = 400) String token) {}

  record Checkout(UUID business, Order order) {}

  record History(
      UUID eventId, String kind, String outcome, String amountPaise, Instant occurredAt) {}

  Checkout checkout(String token, boolean lock) {
    if (!p.sandbox) throw Failure.hidden();
    UUID b, id;
    try {
      String[] fields = p.vault.open("checkout", token).split("/");
      b = UUID.fromString(fields[0]);
      id = UUID.fromString(fields[1]);
    } catch (RuntimeException ex) {
      throw Failure.hidden();
    }
    p.db.sql("select set_config('hd.business',?,true)").param(b.toString()).query().singleRow();
    var order = p.read(b, id, lock);
    if (order.mode() != Mode.SANDBOX || !p.setup(b).enabled()) throw Failure.hidden();
    if (order.link() != null
        && !p.db
            .sql(
                "select exists(select 1 from share_links where business_id=? and id=? and"
                    + " account_id=? and allow_payment and revoked_at is null and"
                    + " expires_at>now())")
            .params(b, order.link(), order.account())
            .query(Boolean.class)
            .single()) throw Failure.hidden();
    return new Checkout(b, order);
  }

  Pending attempt(Attempt input, UUID key) {
    Checkout c = checkout(input.token(), true);
    var o = c.order();
    UUID b = c.business();
    Member m = p.owner(b);
    return p.once.run(
        m.user(),
        b,
        p.internal("checkout/" + o.id(), key),
        "test-transfer",
        input,
        Pending.class,
        () -> {
          if (!p.open(o)) throw conflict("REQUEST_CLOSED");
          p.shares.throttle("checkout", o.id().toString(), 12);
          Paise.of(input.amountPaise(), true);
          UUID id = UUID.randomUUID();
          var event =
              new Event(
                  id,
                  p.setup(b).endpoint(),
                  "TEST",
                  o.id(),
                  input.outcome() == Outcome.FAILED ? Kind.FAILED : Kind.SUCCESS,
                  "test_" + id,
                  null,
                  input.amountPaise(),
                  "INR",
                  p.clock.instant());
          gateway.submit(b, event, input.outcome() == Outcome.MISSED);
          return new Pending(id, input.outcome() == Outcome.MISSED ? "DEFERRED" : "PENDING");
        });
  }

  Pending refund(Member m, UUID payment, Refund body, UUID key) {
    m.owner();
    UUID b = m.business();
    return p.once.run(
        m.user(),
        b,
        key,
        "refund/" + payment,
        body,
        Pending.class,
        () -> {
          var receipt = p.receipt(b, payment, true);
          if (!p.sandbox || receipt.mode() != Mode.SANDBOX || !p.setup(b).enabled())
            throw conflict("SANDBOX_DISABLED");
          long amount = Paise.of(body.amountPaise(), true);
          if (amount
              > Long.parseLong(receipt.amountPaise())
                  - Long.parseLong(receipt.refundedPaise())
                  - Long.parseLong(receipt.pendingPaise())) throw conflict("REFUND_LIMIT");
          var request =
              p.db
                  .sql("select request_id from payments where business_id=? and id=?")
                  .params(b, payment)
                  .query(UUID.class)
                  .single();
          UUID id = UUID.randomUUID();
          p.db
              .sql(
                  "insert into refunds(business_id,id,payment_id,amount,reason,state)"
                      + " values(?,?,?,?,?,'PENDING')")
              .params(b, id, payment, amount, p.vault.seal("refund/" + id, body.reason()))
              .update();
          gateway.submit(
              b,
              new Event(
                  UUID.randomUUID(),
                  p.setup(b).endpoint(),
                  "TEST",
                  request,
                  Kind.REFUND,
                  receipt.reference(),
                  id,
                  body.amountPaise(),
                  "INR",
                  p.clock.instant()),
              false);
          p.scope.audit(m, "REFUND_REQUESTED", id);
          return new Pending(id, "PENDING");
        });
  }

  Result receive(UUID endpoint, Signed delivery) {
    gateway.verify(endpoint, delivery);
    Event e;
    try {
      e = p.json.readValue(delivery.raw(), Event.class);
    } catch (RuntimeException bad) {
      throw invalid();
    }
    if (e == null
        || !endpoint.equals(e.endpoint())
        || !"TEST".equals(e.environment())
        || !"INR".equals(e.currency())
        || e.eventId() == null
        || e.requestId() == null
        || e.kind() == null
        || e.occurredAt() == null
        || e.occurredAt().isAfter(p.clock.instant().plusSeconds(15))
        || e.paymentId() == null
        || !e.paymentId().matches("[A-Za-z0-9_-]{1,100}")
        || ((e.kind() == Kind.REFUND || e.kind() == Kind.REFUND_FAILED) != (e.refundId() != null)))
      throw invalid();
    long amount = Paise.of(e.amountPaise(), true);
    UUID b =
        p.db
            .sql("select business_id from gateway_routes where endpoint=?")
            .param(endpoint)
            .query(UUID.class)
            .single();
    Member m = p.owner(b);
    p.db
        .sql("select business_id from gateways where business_id=? for update")
        .param(b)
        .query()
        .singleRow();
    String payload = p.json.writeValueAsString(e), finger = p.vault.digest(payload);
    var previous =
        p.db
            .sql("select fingerprint from payment_events where business_id=? and id=?")
            .params(b, e.eventId())
            .query(String.class)
            .optional();
    if (previous.isPresent()) {
      if (!previous.get().equals(finger)) throw conflict("EVENT_CHANGED");
      return new Result("DUPLICATE");
    }
    Order o = p.read(b, e.requestId(), true);
    if (o.mode() != Mode.SANDBOX) throw Failure.hidden();
    String result;
    if (e.refundId() != null) result = applyRefund(m, o, e, amount);
    else if (e.kind() == Kind.FAILED) result = "FAILED";
    else {
      var seen =
          p.db
              .sql(
                  "select request_id,amount from payments where business_id=? and mode='SANDBOX'"
                      + " and reference_digest=?")
              .params(b, p.vault.digest("payment/" + b + "/" + e.paymentId()))
              .query((r, i) -> r.getObject(1, UUID.class).equals(o.id()) && r.getLong(2) == amount)
              .optional();
      if (seen.isPresent()) result = seen.get() ? "DUPLICATE" : "REVIEW";
      else if (!p.open(o) || !p.setup(b).enabled() || p.book.find(m, o.account(), true).archived())
        result = "REVIEW";
      else {
        p.record(
            m, o, amount, e.paymentId(), null, e.occurredAt().atZone(Journal.ZONE).toLocalDate());
        result = "CREDITED";
      }
    }
    p.db
        .sql(
            "insert into payment_events(business_id,id,request_id,kind,fingerprint,payload,outcome)"
                + " values(?,?,?,?,?,?,?)")
        .params(
            b,
            e.eventId(),
            o.id(),
            e.kind().name(),
            finger,
            p.vault.seal("event/" + e.eventId(), payload),
            result)
        .update();
    p.scope.audit(m, "PAYMENT_" + result, e.eventId());
    return new Result(result);
  }

  private String applyRefund(Member m, Order order, Event e, long amount) {
    UUID b = m.business();
    record Claim(UUID payment, long amount, String state) {}
    Claim claim =
        p.db
            .sql(
                """
                select r.payment_id,r.amount,r.state from refunds r join payments a on a.business_id=r.business_id and a.id=r.payment_id
                where r.business_id=? and r.id=? and a.request_id=? for update of r
                """)
            .params(b, e.refundId(), order.id())
            .query((r, i) -> new Claim(r.getObject(1, UUID.class), r.getLong(2), r.getString(3)))
            .optional()
            .orElseThrow(Failure::hidden);
    var receipt = p.receipt(b, claim.payment(), true);
    if (!receipt.reference().equals(e.paymentId()) || claim.amount() != amount) throw invalid();
    if (!claim.state().equals("PENDING")) return "DUPLICATE";
    if (e.kind() == Kind.REFUND_FAILED) {
      p.db
          .sql("update refunds set state='FAILED',updated_at=now() where business_id=? and id=?")
          .params(b, e.refundId())
          .update();
      return "REFUND_FAILED";
    }
    long remaining =
        Long.parseLong(receipt.amountPaise()) - Long.parseLong(receipt.refundedPaise()) - amount;
    if (remaining < 0) throw conflict("REFUND_LIMIT");
    var posting =
        p.ledger.refund(
            m,
            order.account(),
            receipt.entryId(),
            remaining,
            e.paymentId(),
            LocalDate.now(p.clock));
    p.db
        .sql(
            "update payments set refunded=refunded+?,current_entry=?,updated_at=now() where"
                + " business_id=? and id=?")
        .params(
            amount,
            remaining == 0 ? receipt.entryId() : posting.entries().getLast().id(),
            b,
            claim.payment())
        .update();
    p.db
        .sql(
            "update refunds set state='CONFIRMED',posting_id=?,updated_at=now() where business_id=?"
                + " and id=?")
        .params(posting.id(), b, e.refundId())
        .update();
    return "REFUNDED";
  }

  Page<History> history(Member m, UUID id, UUID cursor, int limit) {
    m.manage();
    var b = m.business();
    p.read(b, id, false);
    var rows =
        p.db
            .sql(
                "select id,payload,outcome from payment_events where business_id=? and request_id=?"
                    + " and id>? order by id limit ?")
            .params(b, id, start(cursor), size(limit) + 1)
            .query(
                (r, i) -> {
                  var event =
                      p.json.readValue(
                          p.vault.open("event/" + r.getString(1), r.getString(2)), Event.class);
                  return new History(
                      event.eventId(),
                      event.kind().name(),
                      r.getString(3),
                      event.amountPaise(),
                      event.occurredAt());
                })
            .list();
    return page(rows, limit, History::eventId);
  }
}
