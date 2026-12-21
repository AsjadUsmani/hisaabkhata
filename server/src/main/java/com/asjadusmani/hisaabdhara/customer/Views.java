package com.asjadusmani.hisaabdhara.customer;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}/saved-views")
@Transactional
class Views {
  record Filters(
      Directory.State status,
      Book.Kind kind,
      Directory.Sort sort,
      String minPaise,
      String maxPaise,
      @Size(max = 40) String tag,
      Boolean archived,
      LocalDate activityFrom,
      LocalDate activityTo) {
    void validate() {
      long lo = minPaise == null ? 0 : Paise.of(minPaise, false);
      long hi = maxPaise == null ? Long.MAX_VALUE : Paise.of(maxPaise, false);
      if (hi < lo || activityFrom != null && activityTo != null && activityFrom.isAfter(activityTo))
        throw new Failure(400, "INVALID_RANGE");
    }
  }

  record Input(@NotBlank @Size(max = 60) String name, @Valid @NotNull Filters filters) {}

  record View(UUID id, String name, Filters filters) {}

  record Page(List<View> items, UUID nextCursor) {}

  private final Scope scope;
  private final JdbcClient sql;
  private final Once once;
  private final Vault vault;
  private final ObjectMapper json;

  Views(Scope scope, JdbcClient sql, Once once, Vault vault, ObjectMapper json) {
    this.scope = scope;
    this.sql = sql;
    this.once = once;
    this.vault = vault;
    this.json = json;
  }

  @GetMapping
  Page list(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "30") int limit) {
    var member = scope.require(actor, businessId);
    int n = Math.clamp(limit, 1, 100);
    var views =
        sql.sql(
                "select id,definition from saved_views where business_id=? and membership_id=? and"
                    + " id>? order by id limit ?")
            .params(
                businessId, member.membership(), cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(
                (r, i) ->
                    json.readValue(
                        vault.open(member.membership() + "/" + r.getString(1), r.getString(2)),
                        View.class))
            .list();
    return new Page(
        views.size() > n ? views.subList(0, n) : views,
        views.size() > n ? views.get(n - 1).id() : null);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  View create(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Input input) {
    var member = scope.require(actor, businessId);
    input.filters().validate();
    return once.run(
        actor.id(),
        businessId,
        key,
        "view",
        input,
        View.class,
        () -> {
          var view = new View(UUID.randomUUID(), input.name().strip(), input.filters());
          var label =
              vault.digest(member.membership() + "/" + view.name().toLowerCase(Locale.ROOT));
          var definition =
              vault.seal(member.membership() + "/" + view.id(), json.writeValueAsString(view));
          sql.sql(
                  "insert into saved_views(business_id,membership_id,id,label_key,definition)"
                      + " values(?,?,?,?,?)")
              .params(businessId, member.membership(), view.id(), label, definition)
              .update();
          return view;
        });
  }
}
