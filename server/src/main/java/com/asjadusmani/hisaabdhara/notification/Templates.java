package com.asjadusmani.hisaabdhara.notification;

import static com.asjadusmani.hisaabdhara.notification.Notices.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.notification.NoticeStore.Person;
import com.asjadusmani.hisaabdhara.payment.Upi;
import com.asjadusmani.hisaabdhara.report.ReminderStatement;
import com.asjadusmani.hisaabdhara.shared.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

@Service
class Templates {
  final NoticeStore s;
  final ReminderStatement statements;

  Templates(NoticeStore s, ReminderStatement statements) {
    this.s = s;
    this.statements = statements;
  }

  record Text(String value, long revision) {}

  static String base(String language) {
    return switch (language) {
      case "hi" ->
          "नमस्ते {name}, {business} में आपका बकाया {amount} है। खाता देखें या भुगतान करें {link}";
      case "mr" ->
          "नमस्कार {name}, {business} येथे तुमची बाकी {amount} आहे. खाते पाहा किंवा पैसे भरा"
              + " {link}";
      default ->
          "Hello {name}, your balance with {business} is {amount}. View your statement or pay here"
              + " {link}";
    };
  }

  static String footer(String lang) {
    return switch (lang) {
      case "hi" -> "भुगतान कर दिया है तो इसे अनदेखा करें। रिमाइंडर रोकने के लिए खाता खोलें।";
      case "mr" -> "पैसे भरले असल्यास दुर्लक्ष करा. स्मरणपत्रे थांबवण्यासाठी खाते उघडा.";
      default ->
          "If you’ve already paid, please disregard this message. To stop reminders, open your"
              + " statement.";
    };
  }

  static String amount(long value) {
    String whole = Long.toString(value / 100);
    int first = whole.length() - 3;
    StringBuilder result = new StringBuilder("₹");
    for (int i = 0; i < whole.length(); i++) {
      if (i > 0 && i <= first && (first - i) % 2 == 0) result.append(',');
      result.append(whole.charAt(i));
    }
    if (value % 100 > 0) result.append(".").append(String.format(Locale.ROOT, "%02d", value % 100));
    return result.toString();
  }

  static String render(String text, Person person, String business, String url, String language) {
    var values =
        Map.of(
            "{name}",
            person.account().displayName(),
            "{business}",
            business,
            "{amount}",
            amount(person.balance()),
            "{link}",
            url);
    return java.util.regex.Pattern.compile("\\{(?:name|business|amount|link)\\}")
            .matcher(text)
            .replaceAll(m -> java.util.regex.Matcher.quoteReplacement(values.get(m.group())))
        + "\n"
        + footer(language);
  }

  static void validate(String body) {
    String test = body.toLowerCase(Locale.ROOT);
    for (String term : List.of("{name}", "{business}", "{amount}", "{link}")) {
      if (!body.contains(term) || body.indexOf(term) != body.lastIndexOf(term)) throw invalid();
      test = test.replace(term, "");
    }
    if (test.matches(
        "(?s).*(?:[{}<>@/]|www\\.|https?:|police|threat|arrest|legal"
            + " action|court|sham[eि]|defaulter|penalty|jail|violence|harass|धमक|पुलिस|पोलीस|गिरफ्तार|जेल|बदनाम|कारवाई).*"))
      throw new Failure(400, "UNSAFE_TEMPLATE");
  }

  Template read(java.sql.ResultSet r, int n) throws java.sql.SQLException {
    return new Template(
        r.getObject("id", UUID.class),
        Channel.valueOf(r.getString("channel")),
        r.getString("language"),
        r.getString("body"),
        r.getString("status"),
        r.getLong("revision"));
  }

  Template get(UUID b, UUID id) {
    return s.db
        .sql("select * from message_templates where business_id=? and id=?")
        .params(b, id)
        .query(this::read)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  Optional<Template> latest(UUID b, Channel c, String lang) {
    return s.db
        .sql(
            "select * from message_templates where business_id=? and channel=? and language=? order"
                + " by revision desc limit 1")
        .params(b, c.name(), lang)
        .query(this::read)
        .optional();
  }

  Text active(UUID b, Channel c, String lang) {
    var t = latest(b, c, lang);
    if (t.isEmpty()) return new Text(base(lang), 0);
    var v = t.get();
    return Set.of("ACTIVE", "SANDBOX_ONLY").contains(v.status())
        ? new Text(v.body(), v.revision())
        : null;
  }

  Template draft(Member m, UUID previous, Draft input) {
    validate(input.body());
    UUID b = m.business(), id = UUID.randomUUID();
    s.lock(b);
    var current = latest(b, input.channel(), input.language());
    if (!Objects.equals(current.map(Template::id).orElse(null), previous))
      throw conflict("STALE_VERSION");
    s.db
        .sql(
            "insert into message_templates(business_id,id,channel,language,revision,body,status)"
                + " values (?,?,?,?,?,?,?)")
        .params(
            b,
            id,
            input.channel().name(),
            input.language(),
            current.map(Template::revision).orElse(0L) + 1,
            input.body(),
            input.channel() == Channel.EMAIL ? "ACTIVE" : "REQUIRES_APPROVAL")
        .update();
    s.scope.audit(m, "TEMPLATE_REVISED", id);
    return get(b, id);
  }

  Template submit(Member m, UUID id) {
    m.owner();
    if (!s.sandbox) throw conflict("CHANNEL_UNAVAILABLE");
    if (s.db
            .sql(
                "update message_templates set status='SANDBOX_ONLY' where business_id=? and id=?"
                    + " and status='REQUIRES_APPROVAL'")
            .params(m.business(), id)
            .update()
        != 1) throw conflict("STALE_VERSION");
    s.scope.audit(m, "TEMPLATE_SANDBOX_ONLY", id);
    return get(m.business(), id);
  }

  Page<Template> list(UUID b, UUID cursor, int n) {
    return page(
        s.db
            .sql(
                "select * from message_templates where business_id=? and (?::uuid is null or"
                    + " (created_at,id)<(select created_at,id from message_templates where"
                    + " business_id=? and id=?)) order by created_at desc,id desc limit ?")
            .params(b, cursor, b, cursor, limit(n) + 1)
            .query(this::read)
            .list(),
        n,
        Template::id);
  }

  String sample(UUID b, Person p, String body, String lang) {
    return render(body, p, s.business(b).name(), "[statement link]", lang);
  }

  Content compose(Member m, Person p, Candidate c, boolean pdf, boolean chat) {
    var business = s.business(m.business());
    var statement =
        statements.issue(m, p.account().id(), p.sequence(), pdf && c.channel() == Channel.EMAIL);
    String text =
        render(
            active(m.business(), c.channel(), c.language()).value(),
            p,
            business.name(),
            statement.url(),
            c.language());
    String html =
        "<p>"
            + HtmlUtils.htmlEscape(text)
                .replace("\n", "<br>")
                .replace(
                    statement.url(),
                    "<a href=\"" + statement.url() + "\">" + statement.url() + "</a>")
            + "</p>";
    String qr =
        !chat && c.channel() == Channel.WHATSAPP && business.upiId() != null
            ? Upi.create(
                    new Upi.Payee(business.name(), business.upiId()), statement.id(), c.amount())
                .image()
            : null;
    return new Content(
        "Statement from " + business.name().replaceAll("[\\r\\n]", " "),
        text,
        html,
        statement.url(),
        statement.pdf(),
        qr);
  }
}
