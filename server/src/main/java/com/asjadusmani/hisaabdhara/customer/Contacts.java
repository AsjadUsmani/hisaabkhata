package com.asjadusmani.hisaabdhara.customer;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.customer.Book.*;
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
class Contacts {
  static final String PHONE = "^[+][1-9][0-9]{7,14}$";

  record Profile(
      @NotBlank @Size(max = 120) String name,
      @NotNull @Pattern(regexp = PHONE) String mobile,
      @Pattern(regexp = PHONE) String alternateMobile,
      @Email @Size(max = 254) String email,
      @Size(max = 500) String address,
      @Size(max = 15) String gstin,
      @Size(max = 1000) String notes,
      @Size(max = 25) List<@NotBlank @Size(max = 40) String> tags,
      @Pattern(regexp = "en|hi|mr") String preferredLanguage,
      @Pattern(regexp = "EMAIL|SMS|WHATSAPP") String preferredChannel,
      Boolean remindersAllowed) {}

  record Input(
      @NotNull @Valid Profile profile,
      @NotNull @Valid Settings account,
      Boolean confirmDuplicate) {}

  record Customer(
      UUID id, Profile profile, List<Account> accounts, boolean archived, long version) {}

  record Flags(@NotNull Boolean favourite, @NotNull Boolean pinned) {}

  final JdbcClient sql;
  final Book book;
  final Vault vault;
  final Scope scope;
  final ObjectMapper json;
  final Once once;

  Contacts(JdbcClient sql, Book book, Vault vault, Scope scope, ObjectMapper json, Once once) {
    this.sql = sql;
    this.book = book;
    this.vault = vault;
    this.scope = scope;
    this.json = json;
    this.once = once;
  }

  // Only keyed search fragments are persisted alongside the encrypted profile.
  static String[] fragments(Vault vault, UUID b, String... terms) {
    Set<String> keys = new HashSet<>();
    for (String term : terms)
      if (term != null) {
        String s = term.toLowerCase(Locale.ROOT);
        for (int n = 1; n <= 3; n++)
          for (int i = 0; i + n <= s.length(); i++)
            keys.add(vault.digest(b + "/search/" + s.substring(i, i + n)));
      }
    return keys.toArray(String[]::new);
  }

  Customer customer(Member m, UUID id) {
    var accounts =
        book
            .query(m, " and a.customer_id=:id order by a.kind")
            .param("id", id)
            .query(Book::read)
            .list()
            .stream()
            .map(Row::account)
            .toList();
    if (accounts.isEmpty()) throw Failure.hidden();
    return sql.sql("select profile,archived,version from customers where business_id=? and id=?")
        .params(m.business(), id)
        .query(
            (r, i) ->
                new Customer(
                    id,
                    json.readValue(
                        vault.open(m.business() + "/" + id, r.getString(1)), Profile.class),
                    accounts,
                    r.getBoolean(2),
                    r.getLong(3)))
        .single();
  }

  ResponseEntity<Customer> entity(Customer c, int status) {
    return ResponseEntity.status(status).eTag("" + c.version()).body(c);
  }

  @GetMapping("/customers/{customerId}")
  ResponseEntity<Customer> get(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID customerId) {
    return entity(customer(scope.require(actor, businessId), customerId), 200);
  }

  void save(Member m, UUID id, Profile p, boolean duplicate, Long version) {
    UUID b = m.business();
    String phone = vault.digest(b + "/phone/" + p.mobile());
    sql.sql("select pg_advisory_xact_lock(hashtextextended(?,0))").param(phone).query().singleRow();
    if (!duplicate
        && sql.sql(
                "select exists(select 1 from customers where business_id=? and phone_key=? and"
                    + " id<>?)")
            .params(b, phone, id)
            .query(Boolean.class)
            .single()) throw new Failure(409, "DUPLICATE_PHONE");
    String sealed = vault.seal(b + "/" + id, json.writeValueAsString(p));
    String[] keys = fragments(vault, b, p.mobile(), p.alternateMobile(), p.notes());
    String[] tags = p.tags() == null ? new String[0] : p.tags().toArray(String[]::new);
    if (version == null)
      sql.sql(
              "insert into customers (business_id,id,display_name,profile,phone_key,fragments,tags)"
                  + " values(?,?,?,?,?,?,?)")
          .params(b, id, p.name().strip(), sealed, phone, keys, tags)
          .update();
    else if (sql.sql(
                "update customers set"
                    + " display_name=?,profile=?,phone_key=?,fragments=?,tags=?,updated_at=now(),version=version+1"
                    + " where business_id=? and id=? and version=?")
            .params(p.name().strip(), sealed, phone, keys, tags, b, id, version)
            .update()
        != 1) throw new Failure(412, "STALE_VERSION");
    scope.audit(m, version == null ? "CUSTOMER_CREATED" : "CUSTOMER_UPDATED", id);
  }

  @PostMapping("/customers")
  ResponseEntity<Customer> create(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Input input) {
    var m = scope.require(actor, businessId);
    m.manage();
    return entity(
        once.run(
            m.user(),
            businessId,
            key,
            "customer",
            input,
            Customer.class,
            () -> {
              UUID id = UUID.randomUUID();
              save(m, id, input.profile(), Boolean.TRUE.equals(input.confirmDuplicate()), null);
              createAccount(m, id, input.account());
              return customer(m, id);
            }),
        201);
  }

  static long version(String tag) {
    if (!tag.matches("\"[0-9]{1,18}\"")) throw new Failure(412, "STALE_VERSION");
    return Long.parseLong(tag.substring(1, tag.length() - 1));
  }

  @PatchMapping("/customers/{customerId}")
  ResponseEntity<Customer> update(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID customerId,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody Profile input) {
    var m = scope.require(actor, businessId);
    m.manage();
    return entity(
        once.run(
            m.user(),
            businessId,
            key,
            "profile/" + customerId + tag,
            input,
            Customer.class,
            () -> {
              var previous = customer(m, customerId);
              save(
                  m,
                  customerId,
                  input,
                  input.mobile().equals(previous.profile().mobile()),
                  version(tag));
              return customer(m, customerId);
            }),
        200);
  }

  private Long max(Settings t) {
    return t.creditLimitPaise() == null ? null : Paise.of(t.creditLimitPaise(), false);
  }

  private String action(Settings t) {
    return Objects.requireNonNullElse(t.limitAction(), Limit.WARN).name();
  }

  Account createAccount(Member m, UUID person, Settings t) {
    UUID id = UUID.randomUUID();
    sql.sql(
            "insert into accounts"
                + " (business_id,id,customer_id,kind,credit_limit,limit_action,term_days)"
                + " values(?,?,?,?,?,?,?)")
        .params(m.business(), id, person, t.kind().name(), max(t), action(t), t.termDays())
        .update();
    scope.audit(m, "ACCOUNT_CREATED", id);
    return book.find(m, id, false).account();
  }

  @PostMapping("/customers/{customerId}/accounts")
  @ResponseStatus(HttpStatus.CREATED)
  Account add(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID customerId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Settings input) {
    var m = scope.require(actor, businessId);
    m.manage();
    return once.run(
        m.user(),
        businessId,
        key,
        "account/" + customerId,
        input,
        Account.class,
        () -> {
          if (customer(m, customerId).archived()) throw new Failure(409, "ARCHIVED");
          return createAccount(m, customerId, input);
        });
  }

  @GetMapping("/accounts/{accountId}")
  ResponseEntity<Account> account(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId) {
    var a = book.find(scope.require(actor, businessId), accountId, false).account();
    return ResponseEntity.ok().eTag("" + a.version()).body(a);
  }

  @PatchMapping("/accounts/{accountId}")
  ResponseEntity<Account> terms(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody Settings input) {
    var m = scope.require(actor, businessId);
    m.manage();
    var account =
        once.run(
            m.user(),
            businessId,
            key,
            "terms/" + accountId + tag,
            input,
            Account.class,
            () -> {
              if (book.find(m, accountId, true).account().settings().kind() != input.kind())
                throw new Failure(400, "INVALID_INPUT");
              if (sql.sql(
                          "update accounts set"
                              + " credit_limit=?,limit_action=?,term_days=?,version=version+1 where"
                              + " business_id=? and id=? and version=?")
                      .params(
                          max(input),
                          action(input),
                          input.termDays(),
                          businessId,
                          accountId,
                          version(tag))
                      .update()
                  != 1) throw new Failure(412, "STALE_VERSION");
              scope.audit(m, "TERMS_CHANGED", accountId);
              return book.find(m, accountId, false).account();
            });
    return ResponseEntity.ok().eTag("" + account.version()).body(account);
  }

  @PostMapping("/accounts/{accountId}/preferences")
  Flags flags(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID accountId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Flags input) {
    var m = scope.require(actor, businessId);
    book.find(m, accountId, false);
    return once.run(
        m.user(),
        businessId,
        key,
        "flags/" + accountId,
        input,
        Flags.class,
        () -> {
          sql.sql(
                  """
                  insert into account_access(business_id,account_id,membership_id,pinned,favourite) values (?,?,?,?,?)
                  on conflict(business_id,membership_id,account_id) do update set pinned=excluded.pinned,favourite=excluded.favourite
                  """)
              .params(businessId, accountId, m.membership(), input.pinned(), input.favourite())
              .update();
          return input;
        });
  }

  record StatusReason(@NotBlank @Size(max = 500) String reason) {}

  @PostMapping("/customers/{customerId}/{operation:archive|restore}")
  ResponseEntity<Customer> changeStatus(
      @AuthenticationPrincipal Actor actor,
      @PathVariable UUID businessId,
      @PathVariable UUID customerId,
      @PathVariable String operation,
      @RequestHeader("Idempotency-Key") UUID key,
      @RequestHeader("If-Match") String tag,
      @Valid @RequestBody StatusReason input) {
    var m = scope.require(actor, businessId);
    m.manage();
    boolean archive = "archive".equals(operation);
    return entity(
        once.run(
            m.user(),
            businessId,
            key,
            operation + "/" + customerId + tag,
            input,
            Customer.class,
            () -> {
              var old = customer(m, customerId);
              if (old.archived() == archive) throw new Failure(409, "STATUS_CHANGED");
              if (sql.sql(
                          "update customers set archived=?,version=version+1,updated_at=now() where"
                              + " business_id=? and id=? and version=?")
                      .params(archive, businessId, customerId, version(tag))
                      .update()
                  != 1) throw new Failure(412, "STALE_VERSION");
              sql.sql(
                      "insert into"
                          + " customer_status_history(business_id,customer_id,membership_id,archived,reason)"
                          + " values(?,?,?,?,?)")
                  .params(
                      businessId,
                      customerId,
                      m.membership(),
                      archive,
                      vault.seal(businessId + "/" + customerId + "/status", input.reason()))
                  .update();
              scope.audit(m, archive ? "CUSTOMER_ARCHIVED" : "CUSTOMER_RESTORED", customerId);
              return customer(m, customerId);
            }),
        200);
  }
}
