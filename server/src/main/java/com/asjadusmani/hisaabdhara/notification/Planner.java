package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.notification.NoticeStore.Person;
import com.asjadusmani.hisaabdhara.shared.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Planner {
  final NoticeStore s;
  final Templates templates;

  Planner(NoticeStore s, Templates templates) {
    this.s = s;
    this.templates = templates;
  }

  Rule get(UUID b, UUID id) {
    return s.db
        .sql("select * from reminder_rules where business_id=? and id=?")
        .params(b, id)
        .query(this::parse)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  Rule parse(java.sql.ResultSet r, int i) throws java.sql.SQLException {
    UUID id = r.getObject("id", UUID.class);
    return new Rule(id, s.open(id, r.getString("config"), RuleInput.class), r.getLong("version"));
  }

  Page<Rule> list(UUID b, UUID cursor, int n) {
    return page(
        s.db
            .sql(
                "select * from reminder_rules where business_id=? and (?::uuid is null or id>?)"
                    + " order by id limit ?")
            .params(b, cursor, cursor, limit(n) + 1)
            .query(this::parse)
            .list(),
        n,
        Rule::id);
  }

  Rule save(Member m, UUID id, RuleInput input, String tag) {
    UUID b = m.business();
    input.plan().check();
    s.lock(b);
    if (input.plan().accountId() != null) s.person(m, input.plan().accountId(), false);
    if (id == null) {
      id = UUID.randomUUID();
      s.db
          .sql("insert into reminder_rules(business_id,id,config) values(?,?,?)")
          .params(b, id, s.seal(id, input))
          .update();
    } else {
      version(tag, get(b, id).version());
      s.db
          .sql(
              "update reminder_rules set config=?,version=version+1,updated_at=now() where"
                  + " business_id=? and id=?")
          .params(s.seal(id, input), b, id)
          .update();
    }
    s.scope.audit(m, "REMINDER_RULE_SAVED", id);
    return get(b, id);
  }

  List<UUID> accounts(Member m, Plan plan) {
    plan.check();
    if (plan.accountId() != null) {
      s.person(m, plan.accountId(), false);
      return List.of(plan.accountId());
    }
    var ids =
        s.db
            .sql(
                """
                select a.id from accounts a join customers c on c.business_id=a.business_id and c.id=a.customer_id
                where a.business_id=? and a.kind='CUSTOMER' and not c.archived and a.balance>0 and (?::text is null or ?=any(c.tags)) order by a.id limit 1001
                """)
            .params(m.business(), plan.tag(), plan.tag())
            .query(UUID.class)
            .list();
    if (ids.size() > 1000) throw new Failure(422, "NARROW_AUDIENCE");
    return ids;
  }

  Candidate eligible(UUID b, Person p, Plan plan, int cap, boolean chat) {
    if (!p.enabled() || p.balance() <= 0 || p.balance() < Paise.of(plan.minimumPaise(), false))
      return null;
    if (plan.tag() != null
        && !p.profile().path("tags").valueStream().anyMatch(t -> t.asString().equals(plan.tag())))
      return null;
    if (s.capped(b, p.account().id(), cap)) return null;
    for (Channel c : plan.channels()) {
      var contact = p.destination(c);
      if (contact.isBlank()) continue;
      var consent = s.consent(b, p, c);
      if (consent.isEmpty()) continue;
      var cfg = s.channel(b, c);
      if (!chat
          && (cfg.mode() == Mode.OFF
              || cfg.mode() == Mode.RESEND && !cfg.liveAvailable()
              || cfg.mode() == Mode.SANDBOX && !cfg.sandboxAvailable())) continue;
      String lang = consent.get().language();
      var t = templates.active(b, c, lang);
      if (t == null || chat && t.revision() != 0) {
        if (!chat) continue;
        t = new Templates.Text(Templates.base(lang), 0);
      }
      String fingerprint =
          s.vault.digest(
              t.value()
                  + "/"
                  + t.revision()
                  + "/"
                  + cfg.version()
                  + "/"
                  + p.account().displayName());
      return new Candidate(
          p.account().id(),
          c,
          lang,
          s.digest(b, p, c),
          p.balance(),
          chat ? 0 : Long.parseLong(cfg.ratePaise()),
          cfg.mode(),
          fingerprint);
    }
    return null;
  }

  Preview preview(Member m, Plan plan) {
    UUID b = m.business(), id = UUID.randomUUID();
    s.shares.throttle("preview", b.toString(), 20);
    var policy = s.settings(b);
    var ids = accounts(m, plan);
    var selected = new ArrayList<Candidate>();
    var groups = new LinkedHashMap<Channel, Group>();
    long total = 0;
    String sample = null;
    for (var account : ids) {
      var person = s.person(m, account, false);
      var candidate = eligible(b, person, plan, policy.daily(), false);
      if (candidate == null) continue;
      selected.add(candidate);
      Channel c = candidate.channel();
      long price = candidate.rate();
      total = Paise.add(total, price);
      int count = groups.containsKey(c) ? groups.get(c).count() + 1 : 1;
      groups.put(c, new Group(c, candidate.mode(), count, "" + price * count));
      if (sample == null)
        sample =
            templates.sample(
                b,
                person,
                templates.active(b, c, candidate.language()).value(),
                candidate.language());
    }
    var expiry = s.clock.instant().plusSeconds(600);
    s.db
        .sql(
            "insert into reminder_previews(business_id,id,actor,selection,expires_at)"
                + " values(?,?,?,?,?)")
        .params(
            b,
            id,
            m.membership(),
            s.seal(id, new Audience(plan, selected)),
            expiry.atOffset(ZoneOffset.UTC))
        .update();
    return new Preview(
        id,
        expiry,
        selected.size(),
        ids.size() - selected.size(),
        new ArrayList<>(groups.values()),
        "" + total,
        sample,
        policy.nextWindow());
  }

  Batch run(Member m, UUID preview) {
    UUID b = m.business();
    s.shares.throttle("queue", b.toString(), 12);
    var value =
        s.db
            .sql(
                "update reminder_previews set claimed=true where business_id=? and id=? and actor=?"
                    + " and not claimed and expires_at>? returning selection")
            .params(b, preview, m.membership(), s.clock.instant().atOffset(ZoneOffset.UTC))
            .query(String.class)
            .optional()
            .orElseThrow(() -> conflict("PREVIEW_STALE"));
    var data = s.open(preview, value, Audience.class);
    var policy = s.settings(b);
    int queued = 0;
    for (var candidate : data.selected()) {
      var p = s.person(m, candidate.accountId(), false);
      if (candidate.equals(eligible(b, p, data.plan(), policy.daily(), false))
          && queue(
              b,
              new Work(data.plan(), candidate, null, 0, null),
              "manual/" + preview,
              policy.nextWindow())) queued++;
    }
    s.scope.audit(m, "REMINDERS_QUEUED", preview);
    return new Batch(queued, data.selected().size() - queued);
  }

  boolean queue(UUID b, Work work, String occurrence, Instant when) {
    var c = work.candidate();
    UUID id = UUID.randomUUID();
    int inserted =
        s.db
            .sql(
                """
                insert into messages(business_id,id,account_id,occurrence,channel,audience,recipient,state,estimated)
                values(?,?,?,?,?,?,?,'QUEUED',?) on conflict do nothing
                """)
            .params(
                b,
                id,
                c.accountId(),
                occurrence,
                c.channel().name(),
                s.seal(id, work),
                c.hash(),
                c.rate())
            .update();
    if (inserted == 1) s.enqueue(b, id, when);
    return inserted == 1;
  }

  void evaluate(Member m) {
    UUID b = m.business();
    var policy = s.settings(b);
    if (policy.paused() || !policy.inWindow()) return;
    LocalDate today = LocalDate.now(s.clock);
    UUID cursor = null;
    do {
      var rules = list(b, cursor, 50);
      for (var rule : rules.items()) {
        var config = rule.config();
        if (!config.enabled()) continue;
        for (var account : accounts(m, config.plan())) {
          var person = s.person(m, account, false);
          if (!due(config, today, person.account().oldestDue())) continue;
          var c = eligible(b, person, config.plan(), policy.daily(), false);
          if (c != null)
            queue(
                b,
                new Work(config.plan(), c, rule.id(), rule.version(), today),
                "rule/" + rule.id() + "/" + today,
                s.clock.instant());
        }
      }
      cursor = rules.nextCursor();
    } while (cursor != null);
  }

  boolean validRule(UUID b, Work work, Person p) {
    if (work.rule() == null) return true;
    Rule rule = get(b, work.rule());
    return rule.version() == work.revision()
        && rule.config().enabled()
        && work.day().equals(LocalDate.now(s.clock))
        && due(rule.config(), work.day(), p.account().oldestDue());
  }
}
