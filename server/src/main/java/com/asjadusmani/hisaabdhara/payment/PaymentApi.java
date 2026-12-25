package com.asjadusmani.hisaabdhara.payment;

import static com.asjadusmani.hisaabdhara.payment.PaymentEvents.*;
import static com.asjadusmani.hisaabdhara.payment.Payments.*;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Transactional
class PaymentApi {
  private static final String B = "/businesses/{businessId}",
      R = B + "/payment-requests/{requestId}",
      K = "Idempotency-Key";
  private final Payments p;
  private final PaymentEvents events;
  private final PaymentWorker worker;

  PaymentApi(Payments p, PaymentEvents events, PaymentWorker worker) {
    this.p = p;
    this.events = events;
    this.worker = worker;
  }

  private Member member(Actor a, UUID b) {
    var m = p.scope.require(a, b);
    m.manage();
    return m;
  }

  @GetMapping(B + "/gateway")
  Setup setup(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    member(a, businessId).owner();
    return p.setup(businessId);
  }

  @PatchMapping(B + "/gateway")
  Setup toggle(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader(K) UUID key,
      @RequestHeader("If-Match") String version,
      @Valid @RequestBody Toggle input) {
    return p.configure(member(a, businessId), input, version, key);
  }

  @GetMapping(B + "/payment-options")
  Options options(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    member(a, businessId);
    return p.options(businessId);
  }

  @GetMapping(B + "/counter-qr")
  Upi.Code counter(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    member(a, businessId).owner();
    return p.counter(businessId);
  }

  @PostMapping(B + "/accounts/{accountId}/payment-requests")
  @ResponseStatus(HttpStatus.CREATED)
  View create(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader(K) UUID key,
      @Valid @RequestBody Create input) {
    return p.create(member(a, businessId), accountId, input, key, null);
  }

  @GetMapping(B + "/payment-requests")
  Page<View> list(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID accountId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to) {
    return p.list(member(a, businessId), accountId, cursor, limit, from, to);
  }

  @GetMapping(R)
  View read(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId) {
    member(a, businessId);
    return p.view(businessId, p.read(businessId, requestId, false), false, true);
  }

  @PostMapping(R + "/confirmations")
  @ResponseStatus(HttpStatus.CREATED)
  Receipt confirm(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId,
      @RequestHeader(K) UUID key,
      @Valid @RequestBody Manual input) {
    return p.manual(member(a, businessId), requestId, input, key);
  }

  @PostMapping(R + "/matches")
  List<Match> matches(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId,
      @Valid @RequestBody Manual input) {
    var m = member(a, businessId);
    m.owner();
    return p.matches(
        m,
        p.read(businessId, requestId, false),
        Paise.of(input.amountPaise(), true),
        input.reference());
  }

  @PostMapping(R + "/cancel")
  View cancel(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId,
      @RequestHeader(K) UUID key) {
    return p.cancel(member(a, businessId), requestId, key);
  }

  @GetMapping(R + "/payments")
  Page<Receipt> receipts(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    return p.receipts(member(a, businessId), requestId, cursor, limit);
  }

  @GetMapping(R + "/events")
  Page<History> history(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID requestId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    return events.history(member(a, businessId), requestId, cursor, limit);
  }

  @PostMapping(B + "/payments/{paymentId}/reversals")
  Receipt reverse(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID paymentId,
      @RequestHeader(K) UUID key,
      @Valid @RequestBody Correction input) {
    return p.reverse(member(a, businessId), paymentId, input, key);
  }

  @PostMapping(B + "/payments/{paymentId}/refunds")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Pending refund(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID paymentId,
      @RequestHeader(K) UUID key,
      @Valid @RequestBody Refund input) {
    return events.refund(member(a, businessId), paymentId, input, key);
  }

  @PostMapping(B + "/reconciliations")
  @ResponseStatus(HttpStatus.ACCEPTED)
  PaymentWorker.Job reconcile(
      @AuthenticationPrincipal Actor a, @PathVariable UUID businessId, @RequestHeader(K) UUID key) {
    return worker.start(member(a, businessId), key);
  }

  @GetMapping(B + "/jobs/{jobId}")
  PaymentWorker.Job job(
      @AuthenticationPrincipal Actor a, @PathVariable UUID businessId, @PathVariable UUID jobId) {
    return worker.job(member(a, businessId), jobId);
  }

  @GetMapping("/public/payment-options")
  Options publicOptions(HttpServletRequest req) {
    var link = p.shares.require(req);
    if (!link.payment() || link.supplier()) throw Failure.denied();
    return p.options(link.business());
  }

  @PostMapping("/public/payment-requests")
  @ResponseStatus(HttpStatus.CREATED)
  View publicCreate(
      HttpServletRequest req, @RequestHeader(K) UUID key, @Valid @RequestBody Create input) {
    var link = p.shares.require(req);
    if (!link.payment() || link.supplier()) throw Failure.denied();
    return p.create(
        p.owner(link.business()),
        link.account(),
        input,
        p.internal("shared/" + link.id(), key),
        link);
  }

  @GetMapping("/public/payment-requests/{requestId}")
  View publicView(HttpServletRequest req, @PathVariable UUID requestId) {
    var link = p.shares.require(req);
    if (!link.payment()) throw Failure.denied();
    var order = p.read(link.business(), requestId, false);
    if (!link.id().equals(order.link()) || !link.account().equals(order.account()))
      throw Failure.hidden();
    return p.view(link.business(), order, true, true);
  }

  @PostMapping("/public/checkout")
  View inspect(HttpServletRequest req, @Valid @RequestBody Ticket input) {
    p.shares.throttle("inspect", req.getRemoteAddr(), 160);
    var c = events.checkout(input.token(), false);
    return p.view(c.business(), c.order(), true, false);
  }

  @PostMapping("/public/checkout/attempts")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Pending simulate(
      HttpServletRequest req, @RequestHeader(K) UUID key, @Valid @RequestBody Attempt input) {
    p.shares.throttle("simulate", req.getRemoteAddr(), 60);
    return events.attempt(input, key);
  }

  @PostMapping(value = "/webhooks/payments/{provider}/{endpointId}", consumes = "application/json")
  Result receive(
      @PathVariable String provider,
      @PathVariable UUID endpointId,
      HttpServletRequest req,
      @RequestHeader("x-webhook-timestamp") String timestamp,
      @RequestHeader("x-webhook-signature") String signature)
      throws IOException {
    if (!provider.equals("sandbox") || !p.sandbox) throw Failure.hidden();
    p.shares.throttle("callback", req.getRemoteAddr(), 180);
    byte[] raw = req.getInputStream().readNBytes(16385);
    if (raw.length > 16384) throw new Failure(413, "BODY_TOO_LARGE");
    return events.receive(endpointId, new PaymentGateway.Signed(raw, timestamp, signature));
  }
}
