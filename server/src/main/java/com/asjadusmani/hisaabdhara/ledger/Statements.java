package com.asjadusmani.hisaabdhara.ledger;

import static com.asjadusmani.hisaabdhara.ledger.Journal.*;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.shared.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class Statements {
  private final JdbcClient sql;
  private final Vault vault;
  private final ObjectMapper json;

  Statements(JdbcClient sql, Vault vault, ObjectMapper json) {
    this.sql = sql;
    this.vault = vault;
    this.json = json;
  }

  public record Summary(
      String openingPaise,
      String givenPaise,
      String gotPaise,
      String adjustmentsPaise,
      String excludedNetPaise,
      String closingPaise) {}

  public record Page(
      List<Entry> items,
      String nextCursor,
      Summary summary,
      String snapshot,
      LocalDate from,
      LocalDate to) {}

  Details details(ResultSet r) throws SQLException {
    return json.readValue(
        vault.open(r.getString("business_id") + "/" + r.getString("id"), r.getString("details")),
        Details.class);
  }

  private Entry entry(ResultSet r, int index) throws SQLException {
    var d = details(r);
    return new Entry(
        r.getObject("id", UUID.class),
        r.getObject("account_id", UUID.class),
        r.getObject("posting_id", UUID.class),
        r.getString("sequence"),
        r.getString("kind"),
        r.getString("delta"),
        r.getObject("entry_date", LocalDate.class),
        r.getTimestamp("created_at").toInstant(),
        r.getString("actor_id"),
        r.getObject("original_id", UUID.class),
        d.reason(),
        r.getObject("due_date", LocalDate.class),
        r.getString("mode"),
        d.note(),
        d.reference(),
        r.getString("running"),
        r.getBoolean("reversed"),
        r.getBoolean("managed"));
  }

  private static final String HISTORY =
      """
      with history as (
      select e.*,exists(select 1 from payments p where p.business_id=e.business_id and p.account_id=e.account_id and (p.entry_id=e.id or p.current_entry=e.id)) as managed,sum(delta) over(order by entry_date,sequence) as running,
      exists(select 1 from ledger_entries rev where rev.business_id=e.business_id and rev.account_id=e.account_id
      and rev.original_id=e.id and rev.sequence<=:seq) as reversed
      from ledger_entries e where business_id=:business and account_id=:id and sequence<=:seq)
      select * from history
      """;

  private JdbcClient.StatementSpec rows(UUID business, UUID account, long sequence, String tail) {
    return sql.sql(HISTORY + tail)
        .param("business", business)
        .param("id", account)
        .param("seq", sequence);
  }

  List<Entry> posted(Member m, UUID account, long seq, UUID posting) {
    return rows(m.business(), account, seq, " where posting_id=:groupId order by sequence")
        .param("groupId", posting)
        .query(this::entry)
        .list();
  }

  Entry get(Member m, UUID account, long seq, UUID entryId) {
    return rows(m.business(), account, seq, " where id=:eid")
        .param("eid", entryId)
        .query(this::entry)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  public Page read(
      UUID business,
      UUID account,
      long seq,
      PeriodFilter range,
      int offset,
      int limit,
      Mode mode,
      UUID staff) {
    if (offset < 0 || limit < 1 || limit > 100) throw new Failure(400, "INVALID_INPUT");
    String match =
        (mode != null ? " and mode=:mode " : "") + (staff != null ? " and actor_id=:staff " : "");
    var page =
        rows(
                business,
                account,
                seq,
                " where entry_date between :start and :end "
                    + match
                    + " order by entry_date desc,sequence desc limit :size offset :skip")
            .param("start", range.from())
            .param("end", range.to())
            .param("size", limit + 1)
            .param("skip", offset);
    var sums =
        sql.sql(
                """
                with movements as (
                select *,entry_date>=:start as current_period,(true %s) as included from ledger_entries
                where business_id=:business and account_id=:id and sequence<=:seq and entry_date<=:end)
                select coalesce(sum(delta) filter(where not current_period),0),
                coalesce(sum(delta) filter(where current_period and included and kind in ('YOU_GAVE','BOUGHT_ON_CREDIT')),0),
                coalesce(-sum(delta) filter(where current_period and included and kind in ('YOU_GOT','YOU_PAID')),0),
                coalesce(sum(delta) filter(where current_period and included and kind in ('REVERSAL','OPENING','DISCOUNT','WRITE_OFF')),0),
                coalesce(sum(delta) filter(where current_period and not included),0),coalesce(sum(delta),0) from movements
                """
                    .formatted(match))
            .param("business", business)
            .param("id", account)
            .param("seq", seq)
            .param("start", range.from())
            .param("end", range.to());
    for (var query : List.of(page, sums)) {
      if (mode != null) query.param("mode", mode.name());
      if (staff != null) query.param("staff", staff);
    }
    var items = page.query(this::entry).list();
    var summary =
        sums.query(
                (r, i) ->
                    new Summary(
                        r.getString(1),
                        r.getString(2),
                        r.getString(3),
                        r.getString(4),
                        r.getString(5),
                        r.getString(6)))
            .single();
    return new Page(
        items.size() > limit ? items.subList(0, limit) : items,
        items.size() > limit ? "" + (offset + limit) : null,
        summary,
        "" + seq,
        range.from(),
        range.to());
  }
}
