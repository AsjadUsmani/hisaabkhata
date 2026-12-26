package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.ledger.*;
import com.asjadusmani.hisaabdhara.ledger.ReportLedger.Movement;
import com.asjadusmani.hisaabdhara.shared.*;
import java.math.BigInteger;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}/reports")
@Transactional
public class Reports {
  public enum Type {
    RECEIVE_PAY,
    COLLECTIONS_DAY,
    COLLECTIONS_MONTH,
    CASH_FLOW,
    AGEING,
    TOP_DEBTORS,
    PAYMENT_MODES,
    STAFF_ACTIVITY,
    STATEMENT
  }

  record Snapshot(
      String stamp, Type type, LocalDate from, LocalDate to, String cutoff, Instant expires) {}

  public record Row(String label, String amountPaise, String drilldown, int count) {}

  record Detail(
      UUID accountId,
      UUID entryId,
      String name,
      LocalDate entryDate,
      String type,
      String contributionPaise,
      String deltaPaise) {}

  record Page<T>(List<T> items, String nextCursor, String snapshot, LocalDate from, LocalDate to) {}

  record Result(Snapshot spec, List<Row> rows, List<Detail> entries, int matches) {}

  private final Scope scope;
  private final ReportAccess policy;
  private final JdbcClient db;
  private final ReportLedger ledger;
  private final Clock clock;
  private final Vault vault;
  private final ObjectMapper json;

  Reports(
      Scope scope,
      ReportAccess policy,
      JdbcClient db,
      ReportLedger ledger,
      Clock clock,
      Vault vault,
      ObjectMapper json) {
    this.scope = scope;
    this.policy = policy;
    this.db = db;
    this.ledger = ledger;
    this.clock = clock;
    this.vault = vault;
    this.json = json;
  }

  @GetMapping("/access")
  ReportAccess.Rights rights(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    return policy.rights(scope.require(a, businessId));
  }

  private String token(Snapshot s) {
    return vault.seal("report", json.writeValueAsString(s)).replace('+', '-').replace('/', '_');
  }

  private Snapshot verify(Member m, Type type, String value) {
    if (!policy.rights(m).reports()) throw Failure.denied();
    Snapshot s;
    try {
      s =
          json.readValue(
              vault.open("report", value.replace('-', '+').replace('_', '/')), Snapshot.class);
    } catch (RuntimeException e) {
      throw new Failure(400, "INVALID_SNAPSHOT");
    }
    if (s.type() != type || !s.stamp().equals(policy.stamp(m))) throw Failure.hidden();
    if (!s.expires().isAfter(clock.instant())) throw new Failure(410, "SNAPSHOT_EXPIRED");
    return s;
  }

  static void validatePage(int cursor, int limit) {
    if (cursor < 0 || cursor > Integer.MAX_VALUE - 100 || limit < 1 || limit > 100)
      throw new Failure(400, "INVALID_RANGE");
  }

  @GetMapping("/{reportType}")
  Page<Row> page(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable Type reportType,
      @RequestParam(required = false) String snapshot,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(required = false) PeriodFilter.Preset preset,
      @RequestParam(defaultValue = "0") int cursor,
      @RequestParam(defaultValue = "30") int limit) {
    var m = scope.require(a, businessId);
    if (!policy.rights(m).reports()) throw Failure.denied();
    validatePage(cursor, limit);
    if (reportType == Type.STATEMENT) throw new Failure(400, "ACCOUNT_REQUIRED");
    Snapshot spec;
    if (snapshot == null) {
      if (cursor != 0) throw new Failure(400, "INVALID_SNAPSHOT");
      var range = PeriodFilter.of(preset, from, to, LocalDate.now(clock));
      spec =
          new Snapshot(
              policy.stamp(m),
              reportType,
              range.from(),
              range.to(),
              db.sql("select pg_current_snapshot()::text").query(String.class).single(),
              clock.instant().plusSeconds(1800));
      snapshot = token(spec);
    } else spec = verify(m, reportType, snapshot);
    var rows = collect(m, spec, null, 0, 0).rows();
    return new Page<>(
        rows.stream().skip(cursor).limit(limit).toList(),
        rows.size() > cursor + limit ? "" + (cursor + limit) : null,
        snapshot,
        spec.from(),
        spec.to());
  }

  @GetMapping("/{reportType}/entries")
  Page<Detail> entries(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable Type reportType,
      @RequestParam String snapshot,
      @RequestParam String drilldown,
      @RequestParam(defaultValue = "0") int cursor,
      @RequestParam(defaultValue = "30") int limit) {
    validatePage(cursor, limit);
    var m = scope.require(a, businessId);
    var spec = verify(m, reportType, snapshot);
    var result = collect(m, spec, drilldown, cursor, limit);
    if (result.rows().stream().noneMatch(row -> row.drilldown().equals(drilldown)))
      throw Failure.hidden();
    return new Page<>(
        result.entries(),
        result.matches() > cursor + limit ? "" + (cursor + limit) : null,
        snapshot,
        spec.from(),
        spec.to());
  }

  Result export(Member m, Type type, String snapshot) {
    return collect(m, verify(m, type, snapshot), null, 0, 0);
  }

  private static final String[] ageLabels = {
    "No due date", "Not yet due", "0–30 days", "31–60 days", "61–90 days", "91+ days"
  };

  private int band(LocalDate due, LocalDate end) {
    if (due == null) return 0;
    long days = ChronoUnit.DAYS.between(due, end);
    return days < 0 ? 1 : days <= 30 ? 2 : days <= 60 ? 3 : days <= 90 ? 4 : 5;
  }

  private static class Accumulator {
    final String selected;
    final int cursor, limit;
    int matches;
    final Map<String, Row> rows = new TreeMap<>();
    final List<Detail> details = new ArrayList<>();

    Accumulator(String selected, int cursor, int limit) {
      this.selected = selected;
      this.cursor = cursor;
      this.limit = limit;
    }

    void ensure(String key, String label) {
      rows.putIfAbsent(key, new Row(label, "0", key, 0));
    }

    void add(String key, String label, Movement e, BigInteger n) {
      ensure(key, label);
      Row r = rows.get(key);
      rows.put(
          key,
          new Row(label, new BigInteger(r.amountPaise()).add(n).toString(), key, r.count() + 1));
      if (key.equals(selected) && matches++ >= cursor && details.size() < limit)
        details.add(
            new Detail(
                e.accountId(), e.id(), e.name(), e.date(), e.kind(), "" + n, "" + e.delta()));
    }
  }

  private Result collect(Member m, Snapshot s, String selected, int cursor, int limit) {
    var buckets = new Accumulator(selected, cursor, limit);
    boolean position =
        switch (s.type()) {
          case AGEING, TOP_DEBTORS, RECEIVE_PAY -> true;
          default -> false;
        };
    if (s.type() == Type.RECEIVE_PAY) {
      buckets.ensure("1", "To receive");
      buckets.ensure("2", "To pay");
      buckets.ensure("3", "Customer advances");
      buckets.ensure("4", "Supplier advances");
    }
    if (s.type() == Type.AGEING)
      for (int i = 0; i < ageLabels.length; i++) buckets.ensure("" + i, ageLabels[i]);
    ledger.scan(
        m,
        s.cutoff(),
        position ? LocalDate.of(1, 1, 1) : s.from(),
        s.to(),
        s.type() == Type.AGEING,
        group -> {
          Movement account = group.getFirst();
          boolean customer = account.side().equals("CUSTOMER");
          if (s.type() == Type.AGEING) {
            if (!customer) return;
            var open = ledger.open(group);
            for (var e : group)
              if (open.containsKey(e.id())) {
                int band = band(e.due(), s.to());
                buckets.add("" + band, ageLabels[band], e, BigInteger.valueOf(open.get(e.id())));
              }
            return;
          }
          if (position) {
            var total =
                group.stream()
                    .map(e -> BigInteger.valueOf(e.delta()))
                    .reduce(BigInteger.ZERO, BigInteger::add);
            if (total.signum() == 0) return;
            if (s.type() == Type.TOP_DEBTORS) {
              if (customer && total.signum() > 0)
                for (var e : group)
                  buckets.add(
                      "" + account.accountId(), account.name(), e, BigInteger.valueOf(e.delta()));
            } else {
              String key = total.signum() > 0 ? (customer ? "1" : "2") : (customer ? "3" : "4");
              for (var e : group)
                buckets.add(
                    key,
                    buckets.rows.get(key).label(),
                    e,
                    BigInteger.valueOf(e.delta()).multiply(BigInteger.valueOf(total.signum())));
            }
            return;
          }
          for (var e : group) {
            boolean received = e.source().equals("YOU_GOT"), paid = e.source().equals("YOU_PAID");
            BigInteger delta = BigInteger.valueOf(e.delta());
            switch (s.type()) {
              case COLLECTIONS_DAY, COLLECTIONS_MONTH -> {
                if (received) {
                  String key =
                      s.type() == Type.COLLECTIONS_DAY
                          ? e.date().toString()
                          : YearMonth.from(e.date()).toString();
                  buckets.add(key, key, e, delta.negate());
                }
              }
              case CASH_FLOW -> {
                if (received || paid)
                  buckets.add("" + e.date(), "" + e.date(), e, received ? delta.negate() : delta);
              }
              case PAYMENT_MODES -> {
                if (received || paid) {
                  String key = (received ? "Received · " : "Paid · ") + e.mode();
                  buckets.add(key, key, e, delta.negate());
                }
              }
              case STAFF_ACTIVITY -> {
                String key = e.actor() + ":" + e.side();
                buckets.add(
                    key,
                    (customer ? "Customers" : "Suppliers")
                        + " · "
                        + e.actor().toString().substring(0, 8),
                    e,
                    delta);
              }
              default -> throw new IllegalStateException();
            }
          }
        });
    var rows = new ArrayList<>(buckets.rows.values());
    if (s.type() == Type.TOP_DEBTORS)
      rows.sort(
          Comparator.<Row, BigInteger>comparing(r -> new BigInteger(r.amountPaise())).reversed());
    return new Result(s, rows, buckets.details, buckets.matches);
  }
}
