package com.asjadusmani.hisaabdhara.payment;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.*;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.ledger.*;
import com.asjadusmani.hisaabdhara.report.ShareAccess;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
class Payments {
  final JdbcClient db;
  final Scope scope;
  final Vault vault;
  final Once once;
  final Clock clock;
  final ObjectMapper json;
  final Book book;
  final PostingService ledger;
  final ShareAccess shares;
  final boolean sandbox;
  final String origin;

  Payments(
      JdbcClient db,
      Scope scope,
      Vault vault,
      Once once,
      Clock clock,
      ObjectMapper json,
      Book book,
      PostingService ledger,
      ShareAccess shares,
      @Value("${hd.sandbox}") boolean sandbox,
      @Value("${hd.origin}") String origin) {
    this.db = db;
    this.scope = scope;
    this.vault = vault;
    this.once = once;
    this.clock = clock;
    this.json = json;
    this.book = book;
    this.ledger = ledger;
    this.shares = shares;
    this.sandbox = sandbox;
    this.origin = origin;
  }

  enum Mode {
    UPI,
    SANDBOX
  }

  record Setup(boolean available, boolean enabled, long version, UUID endpoint) {}

  record Options(boolean upi, boolean sandbox) {}

  record Toggle(@NotNull Boolean enabled) {}

  record Create(
      @NotNull Mode mode, @NotBlank String amountPaise, @Min(1) @Max(10080) Integer minutes) {}

  record Order(
      UUID id,
      UUID account,
      String accountName,
      UUID link,
      Mode mode,
      long amount,
      Instant expires,
      boolean cancelled,
      String destination,
      long received,
      long refunded,
      String lastEvent) {}

  record View(
      UUID id,
      UUID accountId,
      String accountName,
      Mode mode,
      String amountPaise,
      String receivedPaise,
      String refundedPaise,
      String remainingPaise,
      String state,
      Instant expiresAt,
      String lastEvent,
      Upi.Code qr,
      String checkoutUrl) {}

  record Receipt(
      UUID id,
      UUID entryId,
      String amountPaise,
      String refundedPaise,
      String pendingPaise,
      String reference,
      Mode mode,
      boolean reversed,
      Instant createdAt) {}

  record Page<T>(List<T> items, UUID nextCursor) {}

  record Manual(
      @NotBlank String amountPaise,
      @NotBlank @Pattern(regexp = "[a-zA-Z0-9-]{6,64}") String reference,
      @AssertTrue boolean checkedBank,
      UUID existingEntryId,
      Boolean separateDeposit) {}

  record Match(UUID entryId, LocalDate date, String reference) {}

  record Refund(@NotBlank String amountPaise, @NotBlank @Size(max = 300) String reason) {}

  record Pending(UUID id, String state) {}

  record Result(String status) {}

  static Failure invalid() {
    return new Failure(400, "INVALID_INPUT");
  }

  static Failure conflict(String code) {
    return new Failure(409, code);
  }

  static int size(int limit) {
    if (limit < 1 || limit > 100) throw invalid();
    return limit;
  }

  static <T> Page<T> page(List<T> rows, int n, java.util.function.Function<T, UUID> key) {
    return new Page<>(
        rows.stream().limit(n).toList(), rows.size() > n ? key.apply(rows.get(n - 1)) : null);
  }

  static UUID start(UUID cursor) {
    return cursor == null ? new UUID(0, 0) : cursor;
  }

  Member owner(UUID b) {
    db.sql("select set_config('hd.business',?,true)").param(b.toString()).query().singleRow();
    UUID uid =
        db.sql("select user_id from memberships where business_id=? and active and role='OWNER'")
            .param(b)
            .query(UUID.class)
            .optional()
            .orElseThrow(Failure::hidden);
    Member member = scope.require(new Actor(uid, null, false), b);
    member.owner();
    return member;
  }

  // Disjoint public and internal command identities never consume a user-supplied owner key.
  UUID internal(String name, UUID key) {
    String hex = vault.digest(name + "/" + key);
    return new UUID(
        Long.parseUnsignedLong(hex.substring(0, 16), 16),
        Long.parseUnsignedLong(hex.substring(16, 32), 16));
  }

  Setup setup(UUID b) {
    return db.sql(
            "select enabled,version,endpoint from gateways join gateway_routes using(business_id)"
                + " where business_id=?")
        .param(b)
        .query(
            (r, i) ->
                new Setup(
                    sandbox, sandbox && r.getBoolean(1), r.getLong(2), r.getObject(3, UUID.class)))
        .optional()
        .orElse(new Setup(sandbox, false, 0, null));
  }

  Setup configure(Member m, Toggle input, String version, UUID key) {
    m.owner();
    if (!sandbox) throw new Failure(403, "SANDBOX_DISABLED");
    UUID b = m.business();
    once.run(
        m.user(),
        b,
        key,
        "gateway",
        input,
        Boolean.class,
        () -> {
          db.sql("select id from businesses where id=? for update").param(b).query().singleRow();
          if (!version.equals("\"" + setup(b).version() + "\"")) throw conflict("STALE_VERSION");
          db.sql("insert into gateway_routes values(?,?) on conflict do nothing")
              .params(b, UUID.randomUUID())
              .update();
          db.sql(
                  "insert into gateways(business_id,enabled,secret) values(?,?,?) on"
                      + " conflict(business_id) do update set"
                      + " enabled=excluded.enabled,version=gateways.version+1,updated_at=now()")
              .params(b, input.enabled(), vault.seal("gateway/" + b, vault.token()))
              .update();
          scope.audit(m, input.enabled() ? "SANDBOX_ENABLED" : "SANDBOX_DISABLED", b);
          return true;
        });
    return setup(b);
  }

  Upi.Payee payee(UUID b) {
    String encrypted =
        db.sql("select profile from businesses where id=?").param(b).query(String.class).single();
    var profile = json.readValue(vault.open("business:" + b, encrypted), Businesses.Profile.class);
    return new Upi.Payee(profile.name(), profile.upiId());
  }

  Options options(UUID b) {
    return new Options(payee(b).upiId() != null, setup(b).enabled());
  }

  Upi.Code counter(UUID b) {
    var to = payee(b);
    if (to.upiId() == null) throw conflict("UPI_REQUIRED");
    return Upi.create(to, null, null);
  }

  View create(Member m, UUID accountId, Create input, UUID key, ShareAccess.Link link) {
    m.manage();
    var b = m.business();
    if (link != null
        && (!link.payment()
            || link.supplier()
            || !link.business().equals(b)
            || !link.account().equals(accountId))) throw Failure.denied();
    UUID id =
        once.run(
            m.user(),
            b,
            key,
            "request/" + accountId,
            input,
            UUID.class,
            () -> {
              var account = book.find(m, accountId, true);
              if (account.archived() || account.account().settings().kind() != Book.Kind.CUSTOMER)
                throw invalid();
              long amount = Paise.of(input.amountPaise(), true);
              if (link != null) {
                long due =
                    db.sql(
                            "select coalesce(sum(delta),0) from ledger_entries where business_id=?"
                                + " and account_id=? and sequence<=? and entry_date<=?")
                        .params(b, accountId, link.ceiling(), link.range().to())
                        .query(Long.class)
                        .single();
                if (amount > due
                    || amount > Long.parseLong(account.account().balance().signedPaise()))
                  throw conflict("DUE_CHANGED");
                shares.throttle("request", link.id().toString(), 8);
              }
              UUID ref = UUID.randomUUID();
              String dest = null;
              if (input.mode() == Mode.UPI) {
                var to = payee(b);
                if (to.upiId() == null) throw conflict("UPI_REQUIRED");
                dest = vault.seal("payee/" + ref, json.writeValueAsString(to));
              } else if (!setup(b).enabled()) throw conflict("SANDBOX_DISABLED");
              Instant expiry =
                  clock
                      .instant()
                      .plusSeconds(60L * (input.minutes() == null ? 30 : input.minutes()));
              if (link != null && link.expires().isBefore(expiry)) expiry = link.expires();
              db.sql(
                      "insert into"
                          + " payment_requests(business_id,id,account_id,link_id,mode,requested,destination,expires_at)"
                          + " values (?,?,?,?,?,?,?,?)")
                  .params(
                      b,
                      ref,
                      accountId,
                      link == null ? null : link.id(),
                      input.mode().name(),
                      amount,
                      dest,
                      expiry.atOffset(ZoneOffset.UTC))
                  .update();
              scope.audit(m, link == null ? "PAYMENT_REQUESTED" : "SHARED_PAYMENT_REQUESTED", ref);
              return ref;
            });
    Order o = read(b, id, false);
    if (link != null && !link.id().equals(o.link())) throw Failure.hidden();
    return view(b, o, link != null, true);
  }

  private static final String ORDERS =
      """
      select r.*,c.display_name,
        (select coalesce(sum(amount),0) from payments p where p.business_id=r.business_id and p.request_id=r.id and p.reversed_at is null) as gross,
        (select coalesce(sum(refunded),0) from payments p where p.business_id=r.business_id and p.request_id=r.id) as refunds,
        (select outcome from payment_events e where e.business_id=r.business_id and e.request_id=r.id order by e.created_at desc,e.id desc limit 1) as outcome
      from payment_requests r
      join accounts a on a.business_id=r.business_id and a.id=r.account_id
      join customers c on c.business_id=a.business_id and c.id=a.customer_id
      where r.business_id=?
      """;

  private Order row(java.sql.ResultSet r, int position) throws java.sql.SQLException {
    return new Order(
        r.getObject("id", UUID.class),
        r.getObject("account_id", UUID.class),
        r.getString("display_name"),
        r.getObject("link_id", UUID.class),
        Mode.valueOf(r.getString("mode")),
        r.getLong("requested"),
        r.getTimestamp("expires_at").toInstant(),
        r.getTimestamp("cancelled_at") != null,
        r.getString("destination"),
        r.getLong("gross"),
        r.getLong("refunds"),
        r.getString("outcome"));
  }

  Order read(UUID b, UUID id, boolean lock) {
    if (lock)
      db.sql("select id from payment_requests where business_id=? and id=? for update")
          .params(b, id)
          .query(UUID.class)
          .optional()
          .orElseThrow(Failure::hidden);
    return db.sql(ORDERS + " and r.id=?")
        .params(b, id)
        .query(this::row)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  String state(Order o) {
    if (o.refunded() > 0) return o.received() == o.refunded() ? "REFUNDED" : "PARTLY_REFUNDED";
    if (o.received() >= o.amount()) return o.received() == o.amount() ? "PAID" : "OVERPAID";
    if (o.cancelled()) return "CANCELLED";
    if (!o.expires().isAfter(clock.instant())) return "EXPIRED";
    return o.received() == 0 ? "OPEN" : "PARTIAL";
  }

  boolean open(Order o) {
    return Set.of("OPEN", "PARTIAL").contains(state(o));
  }

  String token(UUID b, UUID id) {
    return vault.seal("checkout", b + "/" + id);
  }

  View view(UUID b, Order o, boolean limited, boolean details) {
    long left = Math.max(o.amount() - o.received(), 0);
    boolean offer = details && open(o);
    var qr =
        offer && o.mode() == Mode.UPI
            ? Upi.create(
                json.readValue(vault.open("payee/" + o.id(), o.destination()), Upi.Payee.class),
                o.id(),
                left)
            : null;
    String checkout =
        offer && o.mode() == Mode.SANDBOX && setup(b).enabled()
            ? origin + "/pay#" + token(b, o.id())
            : null;
    return new View(
        o.id(),
        limited ? null : o.account(),
        limited ? null : o.accountName(),
        o.mode(),
        "" + o.amount(),
        "" + o.received(),
        "" + o.refunded(),
        "" + left,
        state(o),
        o.expires(),
        o.lastEvent(),
        qr,
        checkout);
  }

  Page<View> list(Member m, UUID account, UUID cursor, int limit, LocalDate from, LocalDate to) {
    m.manage();
    var b = m.business();
    size(limit);
    if (from != null && to != null && from.isAfter(to)) throw invalid();
    var rows =
        db.sql(
                ORDERS
                    + """
                    and (?::uuid is null or r.account_id=?)
                    and r.created_at>=? and r.created_at<?
                    and (?::uuid is null or (r.created_at,r.id)<(select created_at,id from payment_requests where business_id=? and id=?))
                    order by r.created_at desc,r.id desc limit ?
                    """)
            .params(
                b,
                account,
                account,
                (from == null ? LocalDate.of(1, 1, 1) : from)
                    .atStartOfDay(Journal.ZONE)
                    .toOffsetDateTime(),
                (to == null ? LocalDate.of(9999, 12, 31) : to)
                    .plusDays(1)
                    .atStartOfDay(Journal.ZONE)
                    .toOffsetDateTime(),
                cursor,
                b,
                cursor,
                limit + 1)
            .query(this::row)
            .list();
    return page(rows.stream().map(o -> view(b, o, false, false)).toList(), limit, View::id);
  }

  View cancel(Member m, UUID id, UUID key) {
    m.manage();
    var b = m.business();
    once.run(
        m.user(),
        b,
        key,
        "cancel",
        id,
        UUID.class,
        () -> {
          if (!open(read(b, id, true))) throw conflict("REQUEST_CLOSED");
          db.sql("update payment_requests set cancelled_at=now() where business_id=? and id=?")
              .params(b, id)
              .update();
          scope.audit(m, "PAYMENT_CANCELLED", id);
          return id;
        });
    return view(b, read(b, id, false), false, true);
  }

  private static final String RECEIPTS =
      """
      select p.*,(select coalesce(sum(r.amount),0) from refunds r where r.business_id=p.business_id and r.payment_id=p.id and r.state='PENDING') pending
      from payments p where business_id=?
      """;

  Receipt receipt(java.sql.ResultSet r, int i) throws java.sql.SQLException {
    UUID id = r.getObject("id", UUID.class);
    return new Receipt(
        id,
        r.getObject("current_entry", UUID.class),
        r.getString("amount"),
        r.getString("refunded"),
        r.getString("pending"),
        vault.open("receipt/" + id, r.getString("reference_value")),
        Mode.valueOf(r.getString("mode")),
        r.getTimestamp("reversed_at") != null,
        r.getTimestamp("created_at").toInstant());
  }

  Page<Receipt> receipts(Member m, UUID id, UUID cursor, int limit) {
    m.manage();
    read(m.business(), id, false);
    return page(
        db.sql(RECEIPTS + " and request_id=? and id>? order by id limit ?")
            .params(m.business(), id, start(cursor), size(limit) + 1)
            .query(this::receipt)
            .list(),
        limit,
        Receipt::id);
  }

  Receipt receipt(UUID b, UUID id, boolean lock) {
    return db.sql(RECEIPTS + " and id=?" + (lock ? " for update of p" : ""))
        .params(b, id)
        .query(this::receipt)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  record Ref(UUID id, String details, LocalDate date, long amount) {}

  List<Match> matches(Member m, Order o, long amount, String reference) {
    m.owner();
    var b = m.business();
    // References live in encrypted ledger details, including pre-Phase-4 receipts.
    var rows =
        db.sql(
                """
                select e.id,e.details,e.entry_date,-e.delta as amount from ledger_entries e where e.business_id=? and e.account_id=? and kind='YOU_GOT' and mode='UPI'
                and not exists(select 1 from ledger_entries r where r.business_id=e.business_id and r.account_id=e.account_id and r.original_id=e.id)
                and not exists(select 1 from payments p where p.business_id=e.business_id and (p.current_entry=e.id or p.entry_id=e.id))
                order by e.entry_date desc,e.sequence desc
                """)
            .params(b, o.account())
            .query(
                (r, i) ->
                    new Ref(
                        r.getObject(1, UUID.class),
                        r.getString(2),
                        r.getObject(3, LocalDate.class),
                        r.getLong(4)))
            .list();
    List<Match> result = new ArrayList<>();
    for (Ref row : rows) {
      var node = json.readTree(vault.open(b + "/" + row.id(), row.details())).get("reference");
      String ref = node == null || node.isNull() ? null : node.asString().trim();
      boolean same = reference.equalsIgnoreCase(ref);
      if (same && row.amount() != amount) throw conflict("REFERENCE_USED");
      if (row.amount() == amount && (same || ref == null || ref.isBlank())) {
        var item = new Match(row.id(), row.date(), ref);
        if (same) result.addFirst(item);
        else if (result.size() < 10) result.add(item);
      }
    }
    return result.stream().limit(10).toList();
  }

  Receipt manual(Member m, UUID request, Manual input, UUID key) {
    m.owner();
    var b = m.business();
    UUID id =
        once.run(
            m.user(),
            b,
            key,
            "confirm/" + request,
            input,
            UUID.class,
            () -> {
              var o = read(b, request, true);
              if (o.mode() != Mode.UPI || !open(o)) throw conflict("REQUEST_CLOSED");
              long amount = Paise.of(input.amountPaise(), true);
              book.find(m, o.account(), true);
              var choices = matches(m, o, amount, input.reference());
              boolean same =
                  choices.stream().anyMatch(c -> input.reference().equalsIgnoreCase(c.reference()));
              if (input.existingEntryId() != null) {
                if (choices.stream()
                    .noneMatch(
                        c ->
                            c.entryId().equals(input.existingEntryId())
                                && (!same || input.reference().equalsIgnoreCase(c.reference()))))
                  throw conflict("REFERENCE_USED");
              } else if (same
                  || !choices.isEmpty() && !Boolean.TRUE.equals(input.separateDeposit()))
                throw conflict("MATCHING_RECEIPT");
              return record(
                  m,
                  o,
                  amount,
                  input.reference().toUpperCase(Locale.ROOT),
                  input.existingEntryId(),
                  LocalDate.now(Journal.ZONE));
            });
    return receipt(b, id, false);
  }

  record Correction(@NotBlank @Size(max = 300) String reason) {}

  Receipt reverse(Member m, UUID payment, Correction input, UUID key) {
    m.owner();
    var b = m.business();
    return once.run(
        m.user(),
        b,
        key,
        "reverse-deposit/" + payment,
        input,
        Receipt.class,
        () -> {
          UUID request =
              db.sql("select request_id from payments where business_id=? and id=?")
                  .params(b, payment)
                  .query(UUID.class)
                  .optional()
                  .orElseThrow(Failure::hidden);
          var order = read(b, request, true);
          var receipt = receipt(b, payment, true);
          if (receipt.mode() != Mode.UPI || receipt.reversed()) throw conflict("MANAGED_RECEIPT");
          ledger.reverseDeposit(m, order.account(), receipt.entryId(), input.reason());
          db.sql(
                  "update payments set reversed_at=now(),updated_at=now() where business_id=? and"
                      + " id=?")
              .params(b, payment)
              .update();
          // A correction must never reactivate a QR that the customer has already used.
          db.sql(
                  "update payment_requests set cancelled_at=coalesce(cancelled_at,now()) where"
                      + " business_id=? and id=?")
              .params(b, request)
              .update();
          scope.audit(m, "UPI_REVERSED", payment);
          return receipt(b, payment, false);
        });
  }

  UUID record(Member m, Order o, long amount, String ref, UUID existing, LocalDate day) {
    var b = m.business();
    String hash = vault.digest("payment/" + b + "/" + ref);
    if (db.sql(
            "select exists(select 1 from payments where business_id=? and mode=? and"
                + " reference_digest=? and reversed_at is null)")
        .params(b, o.mode().name(), hash)
        .query(Boolean.class)
        .single()) throw conflict("REFERENCE_USED");
    Paise.add(o.received(), amount);
    UUID id = UUID.randomUUID(), entry = existing;
    if (entry == null) {
      var input =
          new Journal.Input(
              Journal.Type.YOU_GOT,
              "" + amount,
              day,
              null,
              null,
              Journal.Mode.UPI,
              o.mode() == Mode.UPI ? "Bank-verified by owner" : "Sandbox · test receipt",
              ref,
              null,
              null,
              null);
      entry =
          ledger
              .post(m, o.account(), UUID.randomUUID(), null, null, input)
              .entries()
              .getFirst()
              .id();
    }
    db.sql(
            "insert into"
                + " payments(business_id,id,request_id,account_id,mode,amount,reference_digest,reference_value,entry_id,current_entry)"
                + " values(?,?,?,?,?,?,?,?,?,?)")
        .params(
            b,
            id,
            o.id(),
            o.account(),
            o.mode().name(),
            amount,
            hash,
            vault.seal("receipt/" + id, ref),
            entry,
            entry)
        .update();
    scope.audit(
        m,
        existing == null
            ? (o.mode() == Mode.UPI ? "UPI_CONFIRMED" : "SANDBOX_CREDITED")
            : "RECEIPT_LINKED",
        id);
    return id;
  }

  void enqueue(UUID b, String topic, UUID id) {
    db.sql("insert into outbox(business_id,topic,event_key,object_id) values(?,?,?,?)")
        .params(b, topic, id.toString(), id)
        .update();
    db.sql("insert into payment_routes(business_id,object_id) values(?,?)").params(b, id).update();
  }
}
