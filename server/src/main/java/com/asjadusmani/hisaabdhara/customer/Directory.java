package com.asjadusmani.hisaabdhara.customer;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.customer.Book.*;
import com.asjadusmani.hisaabdhara.shared.*;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}/accounts")
class Directory {
  private final Book book;
  private final Scope scope;
  private final Vault vault;
  private final ObjectMapper json;

  Directory(Book book, Scope scope, Vault vault, ObjectMapper json) {
    this.book = book;
    this.scope = scope;
    this.vault = vault;
    this.json = json;
  }

  enum State {
    DUE,
    ADVANCE,
    SETTLED,
    OVERDUE
  }

  enum Sort {
    HIGHEST_DUE,
    OLDEST_DUE,
    RECENT,
    NAME
  }

  record Totals(
      String receivePaise,
      String payPaise,
      String customerAdvancePaise,
      String supplierAdvancePaise) {}

  record Page(List<Account> items, String nextCursor, Totals totals) {}

  @Transactional
  @GetMapping
  Page list(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @RequestParam(defaultValue = "") String q,
      @RequestParam(required = false) State status,
      @RequestParam(required = false) Kind kind,
      @RequestParam(defaultValue = "RECENT") Sort sort,
      @RequestParam(required = false) String minPaise,
      @RequestParam(required = false) String maxPaise,
      @RequestParam(required = false) String tag,
      @RequestParam(defaultValue = "false") boolean archived,
      @RequestParam(required = false) LocalDate activityFrom,
      @RequestParam(required = false) LocalDate activityTo,
      @RequestParam(defaultValue = "0") int cursor,
      @RequestParam(defaultValue = "30") int limit) {
    var m = scope.require(actor, businessId);
    String word = q.strip().toLowerCase(Locale.ROOT);
    if (word.length() > 100 || cursor < 0 || limit < 1 || limit > 100)
      throw new Failure(400, "INVALID_INPUT");
    new Views.Filters(
            status, kind, sort, minPaise, maxPaise, tag, archived, activityFrom, activityTo)
        .validate();
    String tail = " and c.archived=:archived ";
    if (activityFrom != null) tail += " and a.updated_at>=:startTime ";
    if (activityTo != null) tail += " and a.updated_at<:endTime ";
    if (kind != null) tail += " and a.kind=:kind ";
    if (minPaise != null) tail += " and abs(a.balance::numeric)>=:lo ";
    if (maxPaise != null) tail += " and abs(a.balance::numeric)<=:hi ";
    if (tag != null) tail += " and :tag=any(c.tags) ";
    if (status != null)
      tail +=
          switch (status) {
            case DUE -> " and a.balance>0 ";
            case ADVANCE -> " and a.balance<0 ";
            case SETTLED -> " and a.balance=0 ";
            case OVERDUE -> " and a.oldest_due<(now() at time zone 'Asia/Kolkata')::date ";
          };
    String display =
        "(strpos(lower(c.display_name),:q)>0 or :q <% lower(c.display_name) or (length(:q)>=4 and"
            + " strict_word_similarity(:q,lower(c.display_name))>=0.4) or"
            + " strpos(lower(array_to_string(c.tags,' ')),:q)>0)";
    if (!word.isEmpty())
      tail += " and (" + display + " or c.fragments @> cast(:fragments as text[])) ";
    tail +=
        " order by coalesce(x.pinned,false) desc,"
            + switch (sort) {
              case HIGHEST_DUE -> "a.balance desc";
              case OLDEST_DUE -> "a.oldest_due nulls last";
              case NAME -> "lower(c.display_name)";
              case RECENT -> "a.updated_at desc";
            }
            + ",a.id";
    boolean totalsAllowed = book.can(m, "VIEW_TOTALS");
    String computed = "c.profile, " + display + " as public_match";
    if (word.isEmpty()) {
      computed =
          totalsAllowed
              ? """
               coalesce(sum(a.balance) filter(where a.kind='CUSTOMER' and a.balance>0) over(),0) as receive,
               coalesce(sum(a.balance) filter(where a.kind='SUPPLIER' and a.balance>0) over(),0) as pay,
               coalesce(-sum(a.balance) filter(where a.kind='CUSTOMER' and a.balance<0) over(),0) as customer_advance,
               coalesce(-sum(a.balance) filter(where a.kind='SUPPLIER' and a.balance<0) over(),0) as supplier_advance
              """
              : "null as hidden";
      tail += " limit :pageSize offset :offset";
    }
    var query = book.projected(m, computed, tail).param("archived", archived);
    var zone = ZoneId.of("Asia/Kolkata");
    if (activityFrom != null)
      query.param("startTime", activityFrom.atStartOfDay(zone).toOffsetDateTime());
    if (activityTo != null)
      query.param("endTime", activityTo.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    if (kind != null) query.param("kind", kind.name());
    if (minPaise != null) query.param("lo", Paise.of(minPaise, false));
    if (maxPaise != null) query.param("hi", Paise.of(maxPaise, false));
    if (tag != null) query.param("tag", tag);
    if (!word.isEmpty())
      query.param("q", word).param("fragments", Contacts.fragments(vault, businessId, word));
    if (word.isEmpty()) {
      record Hit(Account account, Totals totals) {}
      var hits =
          query
              .param("pageSize", limit + 1)
              .param("offset", cursor)
              .query(
                  (r, i) ->
                      new Hit(
                          Book.read(r, i).account(),
                          totalsAllowed
                              ? new Totals(
                                  r.getString("receive"),
                                  r.getString("pay"),
                                  r.getString("customer_advance"),
                                  r.getString("supplier_advance"))
                              : null))
              .list();
      Totals current =
          hits.isEmpty()
              ? (totalsAllowed ? new Totals("0", "0", "0", "0") : null)
              : hits.getFirst().totals();
      return new Page(
          hits.stream().limit(limit).map(Hit::account).toList(),
          hits.size() > limit ? String.valueOf((long) cursor + limit) : null,
          current);
    }
    var items = new ArrayList<Account>();
    var sums =
        new BigInteger[] {BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO};
    int count = 0;
    try (var matches =
        query
            .query(
                (r, i) -> {
                  var a = Book.read(r, i).account();
                  if (r.getBoolean("public_match")) return Optional.of(a);
                  var p =
                      json.readValue(
                          vault.open(businessId + "/" + a.customerId(), r.getString("profile")),
                          Contacts.Profile.class);
                  if (p.mobile().contains(word)
                      || p.alternateMobile() != null && p.alternateMobile().contains(word)
                      || p.notes() != null && p.notes().toLowerCase(Locale.ROOT).contains(word))
                    return Optional.of(a);
                  return Optional.<Account>empty();
                })
            .stream()) {
      var iterator = matches.flatMap(Optional::stream).iterator();
      while (iterator.hasNext()) {
        Account a = iterator.next();
        if (count >= cursor && items.size() < limit) items.add(a);
        count++;
        if (totalsAllowed) {
          var value = new BigInteger(a.balance().signedPaise());
          int index = (a.settings().kind() == Kind.CUSTOMER ? 0 : 1) + (value.signum() < 0 ? 2 : 0);
          sums[index] = sums[index].add(value.abs());
        } else if (count > cursor + limit) break;
      }
    }
    Totals totals =
        totalsAllowed ? new Totals("" + sums[0], "" + sums[1], "" + sums[2], "" + sums[3]) : null;
    return new Page(items, count - cursor > limit ? "" + (cursor + limit) : null, totals);
  }
}
