package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.Journal.*;

import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.customer.Book.*;
import com.asjadusmani.hisaabdhara.shared.*;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PostingService {
  private final Book book;
  private final Scope scope;
  private final Once once;
  private final Statements statements;
  private final JdbcClient sql;
  private final Vault vault;
  private final ObjectMapper json;

  PostingService(
      Book book,
      Scope scope,
      Once once,
      Statements statements,
      JdbcClient sql,
      Vault vault,
      ObjectMapper json) {
    this.book = book;
    this.scope = scope;
    this.once = once;
    this.statements = statements;
    this.sql = sql;
    this.vault = vault;
    this.json = json;
  }

  record Command(UUID account, UUID target, Reason reason, Input replacement) {}

  public Posting post(Member m, UUID account, UUID key, UUID target, Reason reason, Input input) {
    var row = book.find(m, account, true);
    if (target != null && !book.can(m, "REVERSE_ENTRIES")) throw Failure.denied();
    if (target != null
        && sql.sql(
                "select exists(select 1 from payments where business_id=? and account_id=? and"
                    + " (entry_id=? or current_entry=?))")
            .params(m.business(), account, target, target)
            .query(Boolean.class)
            .single()) throw new Failure(409, "MANAGED_RECEIPT");
    if (target != null && input != null
        || input != null
            && switch (input.type()) {
              case OPENING, DISCOUNT, WRITE_OFF -> true;
              default -> false;
            }) m.manage();
    return once.run(
        m.user(),
        m.business(),
        key,
        "ledger",
        new Command(account, target, reason, input),
        Posting.class,
        () -> {
          if (row.archived()) throw new Failure(409, "ARCHIVED");
          return commit(m, row, target, reason, input, false);
        });
  }

  public Posting reverseDeposit(Member m, UUID account, UUID entry, String reason) {
    m.owner();
    var row = book.find(m, account, true);
    var previous = statements.get(m, account, row.sequence(), entry);
    if (!"YOU_GOT".equals(previous.type()) || !"UPI".equals(previous.paymentMode()))
      throw invalid();
    return commit(m, row, entry, new Reason(reason, LocalDate.now(ZONE)), null, true);
  }

  // The payment module holds the request and receipt locks. Partial refunds reverse
  // the prior receipt and post only the retained amount, in one ledger group.
  public Posting refund(
      Member m, UUID account, UUID entry, long remainder, String reference, LocalDate date) {
    m.owner();
    var row = book.find(m, account, true);
    var previous = statements.get(m, account, row.sequence(), entry);
    if (!"YOU_GOT".equals(previous.type())
        || remainder < 0
        || remainder >= -Long.parseLong(previous.deltaPaise())) throw invalid();
    var retained =
        remainder == 0
            ? null
            : new Input(
                Type.YOU_GOT,
                "" + remainder,
                date,
                null,
                null,
                Mode.valueOf(previous.paymentMode()),
                "Retained after refund",
                reference,
                null,
                null,
                null);
    return commit(m, row, entry, new Reason("Confirmed refund", date), retained, true);
  }

  private Posting commit(
      Member m, Row row, UUID target, Reason reason, Input input, boolean refund) {
    UUID id = row.account().id(), group = UUID.randomUUID();
    var terms = row.account().settings();
    long seq = row.sequence();
    LocalDate today = LocalDate.now(ZONE);
    Entry old = null;
    if (target != null) {
      old = statements.get(m, id, seq, target);
      if (old.reversed() || old.originalEntryId() != null)
        throw new Failure(409, "ALREADY_REVERSED");
      LocalDate day = reason.entryDate() == null ? today : reason.entryDate();
      if (day.isBefore(old.entryDate()) || day.isAfter(today)) throw invalid();
      append(
          m,
          id,
          group,
          ++seq,
          "REVERSAL",
          -Long.parseLong(old.deltaPaise()),
          day,
          null,
          old.paymentMode(),
          target,
          new Details(null, null, reason.reason(), List.of()));
    }
    UUID settlement = null;
    if (input != null) {
      LocalDate day = input.entryDate();
      Type type = input.type();
      boolean opening = type == Type.OPENING,
          payment = type == Type.YOU_GOT || type == Type.YOU_PAID;
      if (day.isAfter(today)
          || day.getYear() < 1
          || opening != (input.openingDirection() != null)
          || payment != (input.paymentMode() != null)) throw invalid();
      boolean supplier = terms.kind() == Kind.SUPPLIER;
      if (supplier && (type == Type.YOU_GAVE || type == Type.YOU_GOT)
          || !supplier && (type == Type.BOUGHT_ON_CREDIT || type == Type.YOU_PAID)) throw invalid();
      if (opening && row.sequence() != 0 && (old == null || !old.type().equals("OPENING")))
        throw invalid();
      boolean increase =
          type == Type.YOU_GAVE
              || type == Type.BOUGHT_ON_CREDIT
              || input.openingDirection() == Direction.DUE;
      LocalDate due = input.dueDate();
      if (increase && due == null) {
        if (old != null && old.dueDate() != null) due = old.dueDate();
        else if (terms.termDays() != null) due = day.plusDays(terms.termDays());
      }
      if (due != null && (!increase || due.isBefore(day))) throw invalid();
      boolean manual = input.allocationMode() == Method.MANUAL;
      if (manual && (!payment || input.allocations() == null || input.allocations().isEmpty())
          || !manual && input.allocations() != null) throw invalid();
      List<Line> lines = manual ? input.allocations() : List.of();
      if (manual) {
        var open = replay(events(m, id)).remaining();
        for (Line line : lines)
          if (open.getOrDefault(line.dueEntryId(), 0L) < Paise.of(line.amountPaise(), true)
              || statements.get(m, id, seq, line.dueEntryId()).entryDate().isAfter(day))
            throw new Failure(409, "ALLOCATION_CONFLICT");
      }
      long value = Paise.of(input.amountPaise(), true);
      settlement =
          append(
              m,
              id,
              group,
              ++seq,
              type.name(),
              increase ? value : -value,
              day,
              due,
              payment ? input.paymentMode().name() : null,
              null,
              new Details(input.note(), input.reference(), null, lines));
    }
    Projection projection = replay(events(m, id));
    long prior = Long.parseLong(row.account().balance().signedPaise());
    if (input != null
        && !refund
        && projection.balance() > prior
        && terms.creditLimitPaise() != null
        && projection.balance() > Paise.of(terms.creditLimitPaise(), false)) {
      if (terms.limitAction() == Limit.BLOCK) throw new Failure(409, "LIMIT_BLOCKED");
      if (!Boolean.TRUE.equals(input.acknowledgeLimitWarning()))
        throw new Failure(409, "LIMIT_WARNING");
    }
    var changes = allocate(m, id, group, projection);
    Instant time =
        sql.sql(
                """
                update accounts set balance=?,sequence=?,oldest_due=?,updated_at=clock_timestamp(),version=version+1
                where business_id=? and id=? returning updated_at
                """)
            .params(projection.balance(), seq, projection.oldestDue(), m.business(), id)
            .query((r, i) -> r.getTimestamp(1).toInstant())
            .single();
    scope.audit(
        m,
        target == null ? "ENTRY_ADDED" : input == null ? "ENTRY_REVERSED" : "ENTRY_CORRECTED",
        group);
    sql.sql(
            "insert into outbox(business_id,topic,event_key,object_id)"
                + " values(?,'ledger.posted',?,?)")
        .params(m.business(), group.toString(), group)
        .update();
    long applied = 0;
    for (var pair : projection.applied().entrySet())
      if (pair.getKey().payment().equals(settlement)) applied = Paise.add(applied, pair.getValue());
    return new Posting(
        group,
        statements.posted(m, id, seq, group),
        changes,
        Balance.of(projection.balance(), time),
        BigInteger.valueOf(projection.balance()).min(BigInteger.ZERO).negate().toString(),
        "" + applied);
  }

  private UUID append(
      Member m,
      UUID account,
      UUID posting,
      long seq,
      String type,
      long delta,
      LocalDate date,
      LocalDate due,
      String mode,
      UUID original,
      Details d) {
    UUID id = UUID.randomUUID();
    sql.sql(
            """
            insert into ledger_entries(business_id,account_id,id,posting_id,sequence,actor_id,kind,delta,entry_date,due_date,mode,original_id,details)
            values (?,?,?,?,?,?,?,?,?,?,?,?,?)
            """)
        .params(
            m.business(),
            account,
            id,
            posting,
            seq,
            m.membership(),
            type,
            delta,
            date,
            due,
            mode,
            original,
            vault.seal(m.business() + "/" + id, json.writeValueAsString(d)))
        .update();
    return id;
  }

  private List<Event> events(Member m, UUID id) {
    return sql.sql(
            "select * from ledger_entries where business_id=? and account_id=? order by"
                + " entry_date,sequence")
        .params(m.business(), id)
        .query(
            (r, i) ->
                new Event(
                    r.getObject("id", UUID.class),
                    r.getLong("sequence"),
                    r.getString("kind"),
                    r.getLong("delta"),
                    r.getObject("entry_date", LocalDate.class),
                    r.getObject("due_date", LocalDate.class),
                    r.getObject("original_id", UUID.class),
                    r.getLong("delta") < 0 ? statements.details(r).allocations() : List.of()))
        .list();
  }

  private List<Allocation> allocate(Member m, UUID account, UUID posting, Projection projection) {
    var previous = new LinkedHashMap<Pair, Long>();
    sql.sql(
            """
            select settlement_id,due_id,sum(case when action='APPLY' then amount else -amount end) as net
            from payment_allocations where business_id=? and account_id=? group by settlement_id,due_id
            """)
        .params(m.business(), account)
        .query(
            (r, i) -> {
              previous.put(
                  new Pair(r.getObject(1, UUID.class), r.getObject(2, UUID.class)), r.getLong(3));
              return 0;
            })
        .list();
    var pairs = new LinkedHashSet<>(previous.keySet());
    pairs.addAll(projection.applied().keySet());
    var changes = new ArrayList<Allocation>();
    for (var pair : pairs) {
      long change = projection.applied().getOrDefault(pair, 0L) - previous.getOrDefault(pair, 0L);
      if (change == 0) continue;
      String action = change > 0 ? "APPLY" : "RELEASE";
      sql.sql(
              "insert into"
                  + " payment_allocations(business_id,account_id,posting_id,settlement_id,due_id,amount,action)"
                  + " values(?,?,?,?,?,?,?)")
          .params(
              m.business(), account, posting, pair.payment(), pair.due(), Math.abs(change), action)
          .update();
      changes.add(new Allocation(pair.payment(), pair.due(), "" + Math.abs(change), action));
    }
    return changes;
  }
}
