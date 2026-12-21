package com.asjadusmani.hisaabdhara.business;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/businesses/{businessId}")
@Transactional
class AccessPolicy {
  private final JdbcClient sql;
  private final Scope scope;
  private final ObjectMapper json;

  AccessPolicy(JdbcClient sql, Scope scope, ObjectMapper json) {
    this.sql = sql;
    this.scope = scope;
    this.json = json;
  }

  enum Grant {
    VIEW_TOTALS,
    EXPORT,
    REVERSE_ENTRIES,
    MANAGE_REMINDERS
  }

  enum State {
    ACTIVE,
    SUSPENDED,
    REMOVED
  }

  record Profile(UUID id, String language) {}

  record Member(
      UUID id, Profile user, Scope.Role role, List<String> grants, State status, long version) {}

  record Edit(@NotNull Scope.Role role, @NotNull Set<Grant> grants, @NotNull State status) {}

  private Member member(java.sql.ResultSet r, int i) throws java.sql.SQLException {
    return new Member(
        r.getObject("id", UUID.class),
        new Profile(r.getObject("user_id", UUID.class), "en"),
        Scope.Role.valueOf(r.getString("role")),
        Arrays.asList((String[]) r.getArray("grants").getArray()),
        r.getBoolean("removed")
            ? State.REMOVED
            : r.getBoolean("active") ? State.ACTIVE : State.SUSPENDED,
        r.getLong("version"));
  }

  @GetMapping("/members")
  Map<String, Object> members(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "30") int limit) {
    scope.require(a, businessId).owner();
    int n = Math.clamp(limit, 1, 100);
    var items =
        sql.sql("select * from memberships where business_id=? and id>? order by id limit ?")
            .params(businessId, cursor == null ? new UUID(0, 0) : cursor, n + 1)
            .query(this::member)
            .list();
    return items.size() > n
        ? Map.of("items", items.subList(0, n), "nextCursor", items.get(n - 1).id())
        : Map.of("items", items);
  }

  @GetMapping("/members/{memberId}")
  ResponseEntity<Member> detail(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID memberId) {
    scope.require(a, businessId).owner();
    Member found =
        sql.sql("select * from memberships where business_id=? and id=?")
            .params(businessId, memberId)
            .query(this::member)
            .optional()
            .orElseThrow(Failure::hidden);
    return ResponseEntity.ok().eTag(String.valueOf(found.version())).body(found);
  }

  private long version(String tag) {
    if (tag == null) throw new Failure(428, "VERSION_REQUIRED");
    if (!tag.matches("\"[0-9]{1,18}\"")) throw new Failure(412, "STALE_VERSION");
    return Long.parseLong(tag.substring(1, tag.length() - 1));
  }

  @PatchMapping("/members/{memberId}")
  ResponseEntity<Member> edit(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID memberId,
      @RequestHeader(value = "If-Match", required = false) String tag,
      @Valid @RequestBody Edit edit) {
    var m = scope.require(a, businessId);
    m.owner();
    if (m.membership().equals(memberId) || edit.role() == Scope.Role.OWNER) throw Failure.denied();
    var old = detail(a, businessId, memberId).getBody();
    if (old == null || old.status() == State.REMOVED) throw Failure.hidden();
    String grants = String.join(",", edit.grants().stream().map(Enum::name).toList());
    if (sql.sql(
                """
                 update memberships set version=version+1,role=?,active=?,removed=?,grants=string_to_array(?,',')
                 where business_id=? and id=? and version=? and role<>'OWNER'
                """)
            .params(
                edit.role().name(),
                edit.status() == State.ACTIVE,
                edit.status() == State.REMOVED,
                grants,
                businessId,
                memberId,
                version(tag))
            .update()
        != 1) throw new Failure(412, "STALE_VERSION");
    scope.audit(m, "MEMBERSHIP_CHANGED", memberId);
    return detail(a, businessId, memberId);
  }

  record Preferences(
      @NotNull @Pattern(regexp = "LIGHT|DARK|SYSTEM") String theme,
      @NotNull @Pattern(regexp = "INK|TEAL|OCHRE") String accent,
      @NotNull @Pattern(regexp = "COMFORTABLE|COMPACT") String density,
      @NotNull Boolean largeText,
      @NotNull @Pattern(regexp = "en|hi|mr") String language,
      @NotNull @Pattern(regexp = "DD_MM_YYYY|DD_MMM_YYYY|YYYY_MM_DD") String dateFormat,
      @NotNull @Pattern(regexp = "KHATA|REMINDERS|REPORTS|MORE") String home,
      @NotNull @Size(max = 20) List<@NotBlank @Size(max = 50) String> cardOrder) {}

  @GetMapping("/preferences")
  ResponseEntity<Preferences> get(@AuthenticationPrincipal Actor a, @PathVariable UUID businessId) {
    var m = scope.require(a, businessId);
    return sql.sql(
            "select preferences,preference_version from memberships where id=? and business_id=?")
        .params(m.membership(), businessId)
        .query(
            (r, i) ->
                ResponseEntity.ok()
                    .eTag(r.getString(2))
                    .body(
                        r.getString(1) == null
                            ? new Preferences(
                                "SYSTEM",
                                "INK",
                                "COMFORTABLE",
                                false,
                                "en",
                                "DD_MMM_YYYY",
                                "KHATA",
                                List.of())
                            : json.readValue(r.getString(1), Preferences.class)))
        .single();
  }

  @PatchMapping("/preferences")
  ResponseEntity<Preferences> set(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader(value = "If-Match", required = false) String tag,
      @Valid @RequestBody Preferences prefs) {
    var m = scope.require(a, businessId);
    if (sql.sql(
                "update memberships set"
                    + " preferences=?::jsonb,preference_version=preference_version+1 where"
                    + " business_id=? and id=? and preference_version=?")
            .params(json.writeValueAsString(prefs), businessId, m.membership(), version(tag))
            .update()
        != 1) throw new Failure(412, "STALE_VERSION");
    scope.audit(m, "PREFERENCES_UPDATED", m.membership());
    return get(a, businessId);
  }
}
