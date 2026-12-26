package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Transactional
class ReminderApi {
  final NoticeStore s;
  final Planner planner;
  final DeliveryLog log;
  final Alerts alerts;
  final Templates templates;

  ReminderApi(NoticeStore s, Planner planner, DeliveryLog log, Alerts alerts, Templates templates) {
    this.s = s;
    this.planner = planner;
    this.log = log;
    this.alerts = alerts;
    this.templates = templates;
  }

  private Rendered sample(Member m, UUID id, Sample input) {
    var draft = templates.get(m.business(), id);
    var p = s.person(m, input.accountId(), false);
    return new Rendered(templates.sample(m.business(), p, draft.body(), draft.language()));
  }

  private static final String B = "/businesses/{businessId}/";

  @GetMapping(B + "accounts/{accountId}/consents")
  Page<Consent> consents(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return s.history(m, accountId, cursor, limit);
  }

  @PostMapping(B + "accounts/{accountId}/consents")
  Ack decideConsent(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Decision input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "decideConsent" + "/" + accountId,
        input,
        Ack.class,
        () -> s.decide(m, accountId, input, false));
  }

  @GetMapping(B + "channels/{channel}")
  ChannelSetting readChannel(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable Channel channel) {
    var m = s.member(a, businessId);
    m.owner();
    return s.channel(businessId, channel);
  }

  @PatchMapping(B + "channels/{channel}")
  ChannelSetting setChannel(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable Channel channel,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody Change input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "setChannel" + "/" + channel,
        List.of(tag, input),
        ChannelSetting.class,
        () -> s.configure(m, channel, input, tag));
  }

  @GetMapping(B + "templates")
  Page<Template> templates(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return templates.list(businessId, cursor, limit);
  }

  @PostMapping(B + "templates")
  Template writeTemplate(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Draft input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "writeTemplate",
        input,
        Template.class,
        () -> templates.draft(m, null, input));
  }

  @PostMapping(B + "templates/{templateId}/revisions")
  Template reviseTemplate(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID templateId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Draft input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "reviseTemplate" + "/" + templateId,
        input,
        Template.class,
        () -> templates.draft(m, templateId, input));
  }

  @PostMapping(B + "templates/{templateId}/submissions")
  Template submitTemplate(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID templateId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "submitTemplate" + "/" + templateId,
        businessId,
        Template.class,
        () -> templates.submit(m, templateId));
  }

  @PostMapping(B + "templates/{templateId}/previews")
  Rendered sampleTemplate(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID templateId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Sample input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "sampleTemplate" + "/" + templateId,
        input,
        Rendered.class,
        () -> sample(m, templateId, input));
  }

  @GetMapping(B + "reminder-rules")
  Page<Rule> rules(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return planner.list(businessId, cursor, limit);
  }

  @PostMapping(B + "reminder-rules")
  Rule createRule(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody RuleInput input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "createRule",
        input,
        Rule.class,
        () -> planner.save(m, null, input, null));
  }

  @GetMapping(B + "reminder-rules/{ruleId}")
  Rule readRule(
      @AuthenticationPrincipal Actor a, @PathVariable UUID businessId, @PathVariable UUID ruleId) {
    var m = s.member(a, businessId);
    return planner.get(businessId, ruleId);
  }

  @PatchMapping(B + "reminder-rules/{ruleId}")
  Rule editRule(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID ruleId,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody RuleInput input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "editRule" + "/" + ruleId,
        List.of(tag, input),
        Rule.class,
        () -> planner.save(m, ruleId, input, tag));
  }

  @GetMapping(B + "automation")
  Settings automation(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    var m = s.member(a, businessId);
    return s.settings(businessId);
  }

  @PatchMapping(B + "automation")
  Settings changeAutomation(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody Policy input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "changeAutomation",
        List.of(tag, input),
        Settings.class,
        () -> s.save(m, input, tag));
  }

  @PostMapping(B + "reminders/previews")
  Preview previewReminders(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Plan input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "previewReminders",
        input,
        Preview.class,
        () -> planner.preview(m, input));
  }

  @PostMapping(B + "reminders/runs")
  Batch runReminders(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Run input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "runReminders",
        input,
        Batch.class,
        () -> planner.run(m, input.previewId()));
  }

  @GetMapping(B + "messages")
  Page<Message> listMessages(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID accountId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return log.messages(m, accountId, cursor, limit);
  }

  @GetMapping(B + "messages/{messageId}/events")
  Page<History> messageEvents(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID messageId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return log.events(businessId, messageId, cursor, limit);
  }

  @GetMapping(B + "messages/{messageId}/sandbox")
  Content sandboxContent(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID messageId) {
    var m = s.member(a, businessId);
    return log.inbox(businessId, messageId);
  }

  @PostMapping(B + "messages/{messageId}/retry")
  Ack retryMessage(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID messageId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "retryMessage" + "/" + messageId,
        businessId,
        Ack.class,
        () -> log.retry(m, messageId));
  }

  @PostMapping(B + "accounts/{accountId}/click-to-chat")
  Chat handoff(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = s.member(a, businessId);
    var result =
        s.once.run(
            m.user(),
            businessId,
            key,
            "handoff" + "/" + accountId,
            businessId,
            Chat.class,
            () -> log.prepare(m, accountId));
    return log.activeChat(m, accountId, result);
  }

  @PostMapping(B + "messages/{messageId}/opened")
  Ack chatOpened(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID messageId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "chatOpened" + "/" + messageId,
        businessId,
        Ack.class,
        () -> log.opened(m, messageId));
  }

  @PostMapping(B + "rates")
  ChannelSetting createRate(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Rate input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "createRate",
        input,
        ChannelSetting.class,
        () -> s.price(m, input));
  }

  @GetMapping(B + "usage")
  Spend spend(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    var m = s.member(a, businessId);
    return s.usage(m);
  }

  @GetMapping(B + "notifications")
  Page<Notice> inbox(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "25") int limit) {
    var m = s.member(a, businessId);
    return alerts.inbox(m, cursor, limit);
  }

  @PostMapping(B + "notifications/{notificationId}/read")
  Ack readNotification(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID notificationId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "readNotification" + "/" + notificationId,
        businessId,
        Ack.class,
        () -> alerts.read(m, notificationId));
  }

  @GetMapping(B + "notification-settings")
  PrefView readPreferences(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    var m = s.member(a, businessId);
    return alerts.prefs(m);
  }

  @PatchMapping(B + "notification-settings")
  PrefView changePreferences(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody Preferences input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "changePreferences",
        List.of(tag, input),
        PrefView.class,
        () -> alerts.save(m, input, tag));
  }

  @PostMapping(B + "push-subscriptions")
  Ack pushSubscription(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Subscription input) {
    var m = s.member(a, businessId);
    return s.once.run(
        m.user(),
        businessId,
        key,
        "pushSubscription",
        input,
        Ack.class,
        () -> alerts.subscribe(m, input));
  }

  @PostMapping("/public/opt-outs")
  Ack withdraw(HttpServletRequest req, @RequestHeader("Idempotency-Key") UUID key) {
    var link = s.shares.require(req);
    if (link.supplier()) throw Failure.denied();
    var m = s.owner(link.business());
    var internal =
        UUID.nameUUIDFromBytes(
            s.vault
                .digest("withdraw/" + link.id() + "/" + key)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    return s.once.run(
        m.user(),
        m.business(),
        internal,
        "stop",
        link.id(),
        Ack.class,
        () -> {
          for (var c : Channel.values())
            s.decide(m, link.account(), new Decision(c, false, "Statement opt-out", "en"), true);
          return new Ack("OPTED_OUT");
        });
  }

  @PostMapping(value = "/webhooks/messages/resend/events", consumes = "application/json")
  Ack webhook(
      HttpServletRequest req,
      @RequestHeader("svix-id") String id,
      @RequestHeader("svix-timestamp") String stamp,
      @RequestHeader("svix-signature") String sig)
      throws java.io.IOException {
    s.shares.throttle("email-event", req.getRemoteAddr(), 240);
    byte[] bytes = req.getInputStream().readNBytes(65537);
    if (bytes.length > 65536) throw new Failure(413, "BODY_TOO_LARGE");
    return log.callback(id, stamp, sig, bytes);
  }
}
