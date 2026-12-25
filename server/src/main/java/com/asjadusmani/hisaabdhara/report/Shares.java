package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.ledger.*;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Shares {
  private static final String ROOT = "/businesses/{businessId}/accounts/{accountId}/share-links";
  private final Scope scope;
  private final Book book;
  private final JdbcClient db;
  private final Vault vault;
  private final Once once;
  private final ShareAccess sessions;
  private final Statements statements;
  private final ReportAccess access;
  private final String origin;
  private final Clock clock;

  Shares(
      Scope scope,
      Book book,
      JdbcClient db,
      Vault vault,
      Once once,
      ShareAccess sessions,
      Statements statements,
      ReportAccess access,
      @Value("${hd.origin}") String origin,
      Clock clock) {
    this.scope = scope;
    this.book = book;
    this.db = db;
    this.vault = vault;
    this.once = once;
    this.sessions = sessions;
    this.statements = statements;
    this.access = access;
    this.origin = origin;
    this.clock = clock;
  }

  record Request(
      @NotNull LocalDate from,
      @NotNull LocalDate to,
      @NotNull Instant expiresAt,
      @Size(max = 19) String snapshot,
      @NotNull Boolean allowPdf,
      @NotNull Boolean allowDispute,
      Boolean allowPayment) {}

  record Metadata(
      UUID id,
      Instant expiresAt,
      String state,
      LocalDate from,
      LocalDate to,
      boolean allowPdf,
      boolean allowDispute,
      boolean allowPayment,
      String url) {}

  record Links(List<Metadata> items, UUID nextCursor) {}

  record Token(@NotBlank @Size(max = 256) String token) {}

  record Visible(
      UUID id, LocalDate entryDate, String type, String deltaPaise, String runningBalancePaise) {}

  record Shared(
      String businessName,
      Book.Balance balance,
      Statements.Summary summary,
      String snapshot,
      List<Visible> items,
      String nextCursor,
      LocalDate from,
      LocalDate to,
      boolean supplier,
      boolean allowPdf,
      boolean allowDispute,
      boolean allowPayment,
      Instant expiresAt) {}

  private String issue(UUID id, UUID key) {
    return vault.digest("issue/" + id + "/" + key);
  }

  @PostMapping(ROOT)
  @ResponseStatus(HttpStatus.CREATED)
  Metadata create(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Request input) {
    var m = scope.require(a, businessId);
    m.manage();
    var row = book.find(m, accountId, false);
    UUID id =
        once.run(
            a.id(),
            businessId,
            key,
            "link/" + accountId,
            input,
            UUID.class,
            () -> {
              var now = clock.instant();
              if (input.snapshot() != null
                  && !input.snapshot().equals(Long.toString(row.sequence())))
                throw new Failure(409, "STALE_STATEMENT");
              if (input.from().isAfter(input.to())
                  || input.to().isAfter(LocalDate.now(clock))
                  || !input.expiresAt().isAfter(now)
                  || input.expiresAt().isAfter(now.plus(Duration.ofDays(30))))
                throw new Failure(400, "INVALID_RANGE");
              if (Boolean.TRUE.equals(input.allowPayment())
                  && row.account().settings().kind() != Book.Kind.CUSTOMER)
                throw new Failure(400, "INVALID_INPUT");
              UUID ref = UUID.randomUUID();
              db.sql(
                      """
                      insert into share_links(business_id,id,account_id,creator,token_digest,from_date,to_date,ceiling,allow_pdf,allow_dispute,allow_payment,expires_at)
                      values(?,?,?,?,?,?,?,?,?,?,?,?)
                      """)
                  .params(
                      businessId,
                      ref,
                      accountId,
                      m.membership(),
                      vault.digest("link/" + issue(ref, key)),
                      input.from(),
                      input.to(),
                      row.sequence(),
                      input.allowPdf(),
                      input.allowDispute(),
                      Boolean.TRUE.equals(input.allowPayment()),
                      input.expiresAt().atOffset(ZoneOffset.UTC))
                  .update();
              scope.audit(m, "STATEMENT_SHARED", ref);
              return ref;
            });
    boolean live =
        db.sql(
                "select exists(select 1 from share_links where business_id=? and id=? and"
                    + " account_id=? and revoked_at is null and expires_at>now())")
            .params(businessId, id, accountId)
            .query(Boolean.class)
            .single();
    if (!live) throw Failure.hidden();
    return new Metadata(
        id,
        input.expiresAt(),
        "ACTIVE",
        input.from(),
        input.to(),
        input.allowPdf(),
        input.allowDispute(),
        Boolean.TRUE.equals(input.allowPayment()),
        origin + "/s#" + issue(id, key));
  }

  @GetMapping(ROOT)
  Links list(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "30") int limit) {
    var m = scope.require(a, businessId);
    m.manage();
    book.find(m, accountId, false);
    int n = Math.clamp(limit, 1, 100);
    var items =
        db.sql(
                """
                select *,case when revoked_at is not null then 'REVOKED' when expires_at<=now() then 'EXPIRED' else 'ACTIVE' end as state
                from share_links where business_id=? and account_id=? and id>? order by id limit ?
                """)
            .params(businessId, accountId, cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(
                (r, i) ->
                    new Metadata(
                        r.getObject("id", UUID.class),
                        r.getTimestamp("expires_at").toInstant(),
                        r.getString("state"),
                        r.getObject("from_date", LocalDate.class),
                        r.getObject("to_date", LocalDate.class),
                        r.getBoolean("allow_pdf"),
                        r.getBoolean("allow_dispute"),
                        r.getBoolean("allow_payment"),
                        null))
            .list();
    return new Links(
        items.stream().limit(n).toList(), items.size() > n ? items.get(n - 1).id() : null);
  }

  @PostMapping(ROOT + "/{linkId}/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void revoke(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @PathVariable UUID linkId,
      @RequestHeader("Idempotency-Key") UUID key) {
    var m = scope.require(a, businessId);
    m.manage();
    book.find(m, accountId, false);
    once.run(
        a.id(),
        businessId,
        key,
        "revoke/" + accountId,
        linkId,
        Boolean.class,
        () -> {
          if (db.sql(
                      "update share_links set revoked_at=coalesce(revoked_at,now()) where"
                          + " business_id=? and account_id=? and id=?")
                  .params(businessId, accountId, linkId)
                  .update()
              != 1) throw Failure.hidden();
          db.sql("delete from share_sessions where business_id=? and link_id=?")
              .params(businessId, linkId)
              .update();
          scope.audit(m, "STATEMENT_REVOKED", linkId);
          return true;
        });
  }

  @PostMapping("/public/sessions")
  @ResponseStatus(HttpStatus.CREATED)
  ShareAccess.Session exchange(
      @Valid @RequestBody Token token,
      @RequestHeader("Idempotency-Key") UUID key,
      HttpServletRequest req,
      HttpServletResponse res) {
    return sessions.exchange(token.token(), key, req, res);
  }

  @GetMapping("/public/statement")
  Shared read(
      HttpServletRequest req,
      @RequestParam(defaultValue = "0") int cursor,
      @RequestParam(defaultValue = "30") int limit) {
    var link = sessions.require(req);
    var page =
        statements.read(
            link.business(),
            link.account(),
            link.ceiling(),
            link.range(),
            cursor,
            limit,
            null,
            null);
    var rows =
        page.items().stream()
            .map(
                e ->
                    new Visible(
                        e.id(), e.entryDate(), e.type(), e.deltaPaise(), e.runningBalancePaise()))
            .toList();
    return new Shared(
        access.name(link.business()),
        Book.Balance.of(Long.parseLong(page.summary().closingPaise()), clock.instant()),
        page.summary(),
        page.snapshot(),
        rows,
        page.nextCursor(),
        link.range().from(),
        link.range().to(),
        link.supplier(),
        link.pdf(),
        link.dispute(),
        link.payment(),
        link.expires());
  }
}
