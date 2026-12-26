package com.asjadusmani.hisaabdhara.payment;

import com.asjadusmani.hisaabdhara.shared.Failure;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

// Domain events are private to this adapter. No production provider accepts test events.
interface PaymentGateway {
  enum Kind {
    SUCCESS,
    FAILED,
    REFUND,
    REFUND_FAILED
  }

  record Event(
      UUID eventId,
      UUID endpoint,
      String environment,
      UUID requestId,
      Kind kind,
      String paymentId,
      UUID refundId,
      String amountPaise,
      String currency,
      Instant occurredAt) {}

  record Signed(byte[] raw, String timestamp, String signature) {}

  void verify(UUID endpoint, Signed message);

  Signed deliver(UUID endpoint, byte[] raw);

  List<byte[]> missing(UUID business, int limit);

  void submit(UUID business, Event event, boolean deferred);
}

@Component
class LocalGateway implements PaymentGateway {
  private final Payments p;

  LocalGateway(Payments p) {
    this.p = p;
  }

  private byte[] signature(UUID endpoint, String timestamp, byte[] body) {
    if (!p.sandbox) throw Failure.hidden();
    var b =
        p.db
            .sql("select business_id from gateway_routes where endpoint=?")
            .param(endpoint)
            .query(UUID.class)
            .optional()
            .orElseThrow(Failure::hidden);
    p.db.sql("select set_config('hd.business',?,true)").param(b.toString()).query().singleRow();
    var secret =
        p.db
            .sql("select secret from gateways where business_id=?")
            .param(b)
            .query(String.class)
            .single();
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(
          new SecretKeySpec(
              p.vault.open("gateway/" + b, secret).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      mac.update(timestamp.getBytes(StandardCharsets.US_ASCII));
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public void verify(UUID endpoint, Signed message) {
    try {
      if (!message.timestamp().matches("[0-9]{13}")
          || Math.abs(p.clock.millis() - Long.parseLong(message.timestamp())) > 300000
          || !MessageDigest.isEqual(
              signature(endpoint, message.timestamp(), message.raw()),
              Base64.getDecoder().decode(message.signature()))) throw Failure.auth();
    } catch (IllegalArgumentException e) {
      throw Failure.auth();
    }
  }

  public Signed deliver(UUID endpoint, byte[] raw) {
    String timestamp = "" + p.clock.millis();
    return new Signed(
        raw, timestamp, Base64.getEncoder().encodeToString(signature(endpoint, timestamp, raw)));
  }

  public void submit(UUID b, Event event, boolean deferred) {
    if (!p.sandbox) throw Failure.hidden();
    p.db
        .sql(
            "insert into sandbox_transfers(business_id,id,request_id,payload,deferred)"
                + " values(?,?,?,?,?)")
        .params(
            b,
            event.eventId(),
            event.requestId(),
            p.vault.seal("transfer/" + event.eventId(), p.json.writeValueAsString(event)),
            deferred)
        .update();
    if (!deferred) p.enqueue(b, "sandbox.transfer", event.eventId());
  }

  public List<byte[]> missing(UUID b, int limit) {
    return p.db
        .sql(
            """
            select t.id,t.payload from sandbox_transfers t left join payment_events e on (t.business_id,t.id)=(e.business_id,e.id)
            where t.business_id=? and e.id is null order by t.created_at,t.id limit ?
            """)
        .params(b, limit)
        .query(
            (r, i) ->
                p.vault
                    .open("transfer/" + r.getString(1), r.getString(2))
                    .getBytes(StandardCharsets.UTF_8))
        .list();
  }
}
