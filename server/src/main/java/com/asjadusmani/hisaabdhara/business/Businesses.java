package com.asjadusmani.hisaabdhara.business;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/businesses")
@Transactional
public class Businesses {
  private final JdbcClient sql;
  private final Scope scope;
  private final Vault vault;
  private final ObjectMapper json;
  private final Once once;

  Businesses(JdbcClient sql, Scope scope, Vault vault, ObjectMapper json, Once once) {
    this.sql = sql;
    this.scope = scope;
    this.vault = vault;
    this.json = json;
    this.once = once;
  }

  public record Profile(
      @NotBlank @Size(max = 100) String name,
      @NotBlank @Size(max = 60) String type,
      @Size(max = 500) String address,
      @Pattern(regexp = "[0-9A-Z]{15}") String gstin,
      @Pattern(regexp = "[+][1-9][0-9]{7,14}") String contact,
      @Pattern(regexp = "[a-zA-Z0-9._-]{2,128}@[a-zA-Z0-9.-]{2,64}") String upiId,
      @Size(max = 250) String footer) {}

  record Business(
      UUID id,
      Profile profile,
      Scope.Role role,
      String timezone,
      String onboardingStep,
      long version) {}

  record Audit(UUID id, UUID actorId, String action, UUID objectId, Instant occurredAt) {}

  String seal(UUID b, Profile value) {
    return vault.seal("business:" + b, json.writeValueAsString(value));
  }

  Business read(Scope.Member m) {
    return sql.sql("select profile,version from businesses where id=?")
        .param(m.business())
        .query(
            (rs, i) -> {
              Profile p =
                  json.readValue(
                      vault.open("business:" + m.business(), rs.getString(1)), Profile.class);
              if (m.role() != Scope.Role.OWNER)
                p = new Profile(p.name(), p.type(), null, null, null, null, null);
              return new Business(
                  m.business(), p, m.role(), "Asia/Kolkata", "CUSTOMER", rs.getLong(2));
            })
        .optional()
        .orElseThrow(Failure::hidden);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Business create(
      @AuthenticationPrincipal Actor actor,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestBody @Valid Profile p) {
    UUID id =
        UUID.nameUUIDFromBytes(
            (actor.id() + "/business/" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    scope.bind(actor, id);
    UUID subject = actor.id();
    // A reused command must not disclose an old owner's private profile after access is revoked.
    boolean exists =
        sql.sql("select exists(select 1 from businesses where id=?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (exists) scope.require(actor, id).owner();
    return once.run(
        subject,
        id,
        key,
        "new-business",
        p,
        Business.class,
        () -> {
          sql.sql("insert into businesses(id,name,type,profile) values(?,?,?,?)")
              .params(id, p.name(), p.type(), seal(id, p))
              .update();
          sql.sql("insert into memberships(id,business_id,user_id,role) values(?,?,?,'OWNER')")
              .params(UUID.randomUUID(), id, subject)
              .update();
          var owner = scope.require(actor, id);
          scope.audit(owner, "BUSINESS_CREATED", id);
          return read(owner);
        });
  }

  @GetMapping
  Map<String, Object> list(
      @AuthenticationPrincipal Actor a,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam(required = false) UUID cursor) {
    scope.bind(a, new UUID(0, 0));
    int n = Math.clamp(limit, 1, 100);
    var ids =
        sql.sql(
                "select business_id from memberships where user_id=? and active and business_id>?"
                    + " order by business_id limit ?")
            .params(a.id(), cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(UUID.class)
            .list();
    var rows = ids.stream().limit(n).map(id -> read(scope.require(a, id))).toList();
    return ids.size() > n
        ? Map.of("items", rows, "nextCursor", ids.get(n - 1))
        : Map.of("items", rows);
  }

  @GetMapping("/{businessId}")
  ResponseEntity<Business> detail(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    var b = read(scope.require(a, businessId));
    return ResponseEntity.ok().eTag(Long.toString(b.version())).body(b);
  }

  @PatchMapping("/{businessId}")
  ResponseEntity<Business> change(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader(value = "If-Match", required = false) String version,
      @RequestBody @Valid Profile p) {
    var m = scope.require(a, businessId);
    m.owner();
    if (version == null) throw new Failure(428, "VERSION_REQUIRED");
    var current = read(m);
    if (!version.equals("\"" + current.version() + "\"")) throw new Failure(412, "STALE_VERSION");
    if (sql.sql(
                "update businesses set name=?,type=?,profile=?,updated_at=now(),version=version+1"
                    + " where id=? and version=?")
            .params(p.name(), p.type(), seal(businessId, p), businessId, current.version())
            .update()
        != 1) throw new Failure(412, "STALE_VERSION");
    scope.audit(m, "BUSINESS_UPDATED", businessId);
    return detail(a, businessId);
  }

  @GetMapping("/{businessId}/audit")
  Map<String, Object> audit(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam(required = false) UUID cursor) {
    scope.require(a, businessId).owner();
    int n = Math.clamp(limit, 1, 100);
    var rows =
        sql.sql(
                """
                select id,actor_id,action,object_id,created_at from audit_logs where business_id=?
                and (?::uuid is null or (created_at,id)<(select created_at,id from audit_logs where id=? and business_id=?))
                order by created_at desc,id desc limit ?
                """)
            .params(businessId, cursor, cursor, businessId, n + 1)
            .query(
                (rs, i) ->
                    new Audit(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getString(3),
                        rs.getObject(4, UUID.class),
                        rs.getTimestamp(5).toInstant()))
            .list();
    return rows.size() > n
        ? Map.of("items", rows.subList(0, n), "nextCursor", rows.get(n - 1).id())
        : Map.of("items", rows);
  }
}
