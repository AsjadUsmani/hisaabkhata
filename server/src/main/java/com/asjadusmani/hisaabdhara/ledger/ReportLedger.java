package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.Journal.*;

import com.asjadusmani.hisaabdhara.business.Scope.*;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class ReportLedger {
  private final JdbcTemplate sql;
  private final Statements statements;

  ReportLedger(JdbcTemplate sql, Statements statements) {
    this.sql = sql;
    this.statements = statements;
  }

  public record Movement(
      UUID accountId,
      String name,
      String side,
      UUID id,
      long sequence,
      LocalDate date,
      LocalDate due,
      String kind,
      long delta,
      String mode,
      UUID actor,
      UUID original,
      String source,
      List<Line> manual) {}

  public Map<UUID, Long> open(List<Movement> rows) {
    var events =
        rows.stream()
            .map(
                e ->
                    new Event(
                        e.id(),
                        e.sequence(),
                        e.kind(),
                        e.delta(),
                        e.date(),
                        e.due(),
                        e.original(),
                        e.manual()))
            .toList();
    return replay(events).remaining();
  }

  /**
   * Backdated corrections require the same ordering and replay as posting. Keep one account in
   * memory.
   */
  public void scan(
      Member m,
      String cutoff,
      LocalDate from,
      LocalDate to,
      boolean ageing,
      Consumer<List<Movement>> consumer) {
    String query =
        """
        select e.business_id,e.account_id,c.display_name,a.kind as side,e.id,e.sequence,e.entry_date,e.due_date,
        e.kind,e.delta,e.mode,e.actor_id,e.original_id,coalesce(o.kind,e.kind) as source,
        case when ? and e.delta<0 then e.details end as details
        from ledger_entries e
        join accounts a on (a.business_id,a.id)=(e.business_id,e.account_id)
        join customers c on (c.business_id,c.id)=(a.business_id,a.customer_id)
        left join ledger_entries o on (o.business_id,o.account_id,o.id)=(e.business_id,e.account_id,e.original_id)
        where e.business_id=? and e.entry_date between ? and ? and pg_visible_in_snapshot(e.posting_xid,?::pg_snapshot)
        and (? or exists(select from account_access x where x.business_id=e.business_id and x.account_id=e.account_id and x.membership_id=? and x.assigned))
        order by e.account_id,e.entry_date,e.sequence
        """;
    List<Movement> group = new ArrayList<>();
    sql.query(
        conn -> {
          var st = conn.prepareStatement(query);
          st.setFetchSize(512);
          st.setBoolean(1, ageing);
          st.setObject(2, m.business());
          st.setObject(3, from);
          st.setObject(4, to);
          st.setString(5, cutoff);
          st.setBoolean(6, m.role() != Role.STAFF);
          st.setObject(7, m.membership());
          return st;
        },
        (org.springframework.jdbc.core.RowCallbackHandler)
            r -> {
              var id = r.getObject("account_id", UUID.class);
              if (!group.isEmpty() && !group.getFirst().accountId().equals(id)) {
                consumer.accept(group);
                group.clear();
              }
              group.add(
                  new Movement(
                      id,
                      r.getString("display_name"),
                      r.getString("side"),
                      r.getObject("id", UUID.class),
                      r.getLong("sequence"),
                      r.getObject("entry_date", LocalDate.class),
                      r.getObject("due_date", LocalDate.class),
                      r.getString("kind"),
                      r.getLong("delta"),
                      r.getString("mode"),
                      r.getObject("actor_id", UUID.class),
                      r.getObject("original_id", UUID.class),
                      r.getString("source"),
                      r.getString("details") == null
                          ? List.of()
                          : statements.details(r).allocations()));
            });
    if (!group.isEmpty()) consumer.accept(group);
  }
}
