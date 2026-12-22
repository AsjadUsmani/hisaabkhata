package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Disputes {
  private final JdbcClient db;
  private final Vault vault;
  private final ShareAccess sessions;
  private final Scope scope;
  private final Once once;

  Disputes(JdbcClient db, Vault vault, ShareAccess sessions, Scope scope, Once once) {
    this.db = db;
    this.vault = vault;
    this.sessions = sessions;
    this.scope = scope;
    this.once = once;
  }

  record Input(@NotNull UUID entryId, @NotBlank @Size(max = 1000) String reason) {}

  enum Decision {
    UNDER_REVIEW,
    RESOLVED,
    DECLINED
  }

  record Resolution(@NotNull Decision decision, @NotBlank @Size(max = 1000) String reason) {}

  record Item(
      UUID id,
      UUID entryId,
      String state,
      Instant createdAt,
      UUID accountId,
      String name,
      String reason,
      String decision,
      String deltaPaise,
      java.time.LocalDate entryDate) {}

  record Page(List<Item> items, UUID nextCursor) {}

  @PostMapping("/public/statement/disputes")
  @ResponseStatus(HttpStatus.CREATED)
  Item raise(
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Input input,
      HttpServletRequest req) {
    var link = sessions.require(req);
    if (!link.dispute()) throw Failure.denied();
    sessions.throttle("dispute", link.id().toString(), 10);
    var id = UUID.randomUUID();
    String fingerprint = vault.digest(input.entryId() + "/" + input.reason());
    int inserted =
        db.sql(
                """
                insert into disputes(business_id,account_id,id,link_id,entry_id,reason,command_id,fingerprint)
                select business_id,account_id,?,?,id,?,?,? from ledger_entries where business_id=? and account_id=? and id=?
                and sequence<=? and entry_date between ? and ?
                on conflict (business_id,link_id,command_id) do nothing
                """)
            .params(
                id,
                link.id(),
                vault.seal("dispute/" + id, input.reason()),
                key,
                fingerprint,
                link.business(),
                link.account(),
                input.entryId(),
                link.ceiling(),
                link.range().from(),
                link.range().to())
            .update();
    if (inserted == 1)
      db.sql(
              "insert into outbox(business_id,topic,event_key,object_id)"
                  + " values(?,'dispute.opened',?,?)")
          .params(link.business(), id.toString(), id)
          .update();
    return db.sql("select * from disputes where business_id=? and link_id=? and command_id=?")
        .params(link.business(), link.id(), key)
        .query(
            (r, i) -> {
              if (!fingerprint.equals(r.getString("fingerprint")))
                throw new Failure(409, "IDEMPOTENCY_KEY_REUSED");
              return new Item(
                  r.getObject("id", UUID.class),
                  input.entryId(),
                  r.getString("state"),
                  r.getTimestamp("created_at").toInstant(),
                  null,
                  null,
                  null,
                  null,
                  null,
                  null);
            })
        .optional()
        .orElseThrow(Failure::hidden);
  }

  private static final String READ =
      """
      select d.*,c.display_name,e.delta,e.entry_date from disputes d
      join accounts a on (a.business_id,a.id)=(d.business_id,d.account_id)
      join customers c on (c.business_id,c.id)=(a.business_id,a.customer_id)
      join ledger_entries e on (e.business_id,e.account_id,e.id)=(d.business_id,d.account_id,d.entry_id)
      where d.business_id=?
      """;

  private Item read(ResultSet r, int index) throws SQLException {
    UUID id = r.getObject("id", UUID.class);
    return new Item(
        id,
        r.getObject("entry_id", UUID.class),
        r.getString("state"),
        r.getTimestamp("created_at").toInstant(),
        r.getObject("account_id", UUID.class),
        r.getString("display_name"),
        vault.open("dispute/" + id, r.getString("reason")),
        r.getString("decision") == null
            ? null
            : vault.open("decision/" + id, r.getString("decision")),
        r.getString("delta"),
        r.getObject("entry_date", java.time.LocalDate.class));
  }

  @GetMapping("/businesses/{businessId}/disputes")
  Page list(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "30") int limit) {
    scope.require(a, businessId).manage();
    int n = Math.clamp(limit, 1, 100);
    var items =
        db.sql(READ + " and d.id>? order by d.id limit ?")
            .params(businessId, cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(this::read)
            .list();
    return new Page(
        items.stream().limit(n).toList(), items.size() > n ? items.get(n - 1).id() : null);
  }

  @PostMapping("/businesses/{businessId}/disputes/{disputeId}/decisions")
  Item decide(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID disputeId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Resolution input) {
    var m = scope.require(a, businessId);
    m.manage();
    return once.run(
        a.id(),
        businessId,
        key,
        "decide/" + disputeId,
        input,
        Item.class,
        () -> {
          var old =
              db.sql(READ + " and d.id=? for update of d")
                  .params(businessId, disputeId)
                  .query(this::read)
                  .optional()
                  .orElseThrow(Failure::hidden);
          if (!old.state().equals("OPEN")
              && (!old.state().equals("UNDER_REVIEW") || input.decision() == Decision.UNDER_REVIEW))
            throw new Failure(409, "DISPUTE_CLOSED");
          db.sql(
                  "update disputes set"
                      + " state=?,decision=?,reviewer=?,updated_at=now(),version=version+1 where"
                      + " business_id=? and id=?")
              .params(
                  input.decision().name(),
                  vault.seal("decision/" + disputeId, input.reason()),
                  m.membership(),
                  businessId,
                  disputeId)
              .update();
          scope.audit(m, "DISPUTE_" + input.decision(), disputeId);
          return db.sql(READ + " and d.id=?")
              .params(businessId, disputeId)
              .query(this::read)
              .single();
        });
  }
}
