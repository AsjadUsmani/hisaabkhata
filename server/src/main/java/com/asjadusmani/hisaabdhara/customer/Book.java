package com.asjadusmani.hisaabdhara.customer;

import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.business.Scope.Role;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.validation.constraints.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class Book {
  public enum Kind {
    CUSTOMER,
    SUPPLIER
  }

  public enum Limit {
    WARN,
    BLOCK
  }

  public record Settings(
      @NotNull Kind kind,
      String creditLimitPaise,
      Limit limitAction,
      @Min(0) @Max(36500) Integer termDays) {}

  public record Balance(String signedPaise, String state, Instant asOf) {
    public static Balance of(long value, Instant time) {
      return new Balance("" + value, value == 0 ? "SETTLED" : value < 0 ? "ADVANCE" : "DUE", time);
    }
  }

  public record Account(
      UUID id,
      UUID customerId,
      String displayName,
      Settings settings,
      Balance balance,
      LocalDate oldestDue,
      Instant lastActivity,
      boolean pinned,
      boolean favourite,
      boolean archived,
      long version) {}

  public record Row(Account account, long sequence, boolean archived) {}

  final JdbcClient sql;

  public Book(JdbcClient sql) {
    this.sql = sql;
  }

  static final String BASE =
      """
      select a.*,c.display_name,c.archived,c.profile,x.pinned,x.favourite from accounts a
      join customers c on c.business_id=a.business_id and c.id=a.customer_id
      left join account_access x on x.business_id=a.business_id and x.account_id=a.id and x.membership_id=:member
      where a.business_id=:business and (:allAccounts or x.assigned)
      """;

  JdbcClient.StatementSpec query(Member m, String tail) {
    return projected(m, "c.profile", tail);
  }

  JdbcClient.StatementSpec projected(Member m, String columns, String tail) {
    return sql.sql(BASE.replace("c.profile", columns) + tail)
        .param("business", m.business())
        .param("member", m.membership())
        .param("allAccounts", m.role() != Role.STAFF);
  }

  static Row read(ResultSet r, int ignored) throws SQLException {
    Instant time = r.getTimestamp("updated_at").toInstant();
    Settings terms =
        new Settings(
            Kind.valueOf(r.getString("kind")),
            r.getString("credit_limit"),
            Limit.valueOf(r.getString("limit_action")),
            r.getObject("term_days", Integer.class));
    return new Row(
        new Account(
            r.getObject("id", UUID.class),
            r.getObject("customer_id", UUID.class),
            r.getString("display_name"),
            terms,
            Balance.of(r.getLong("balance"), time),
            r.getObject("oldest_due", LocalDate.class),
            time,
            r.getBoolean("pinned"),
            r.getBoolean("favourite"),
            r.getBoolean("archived"),
            r.getLong("version")),
        r.getLong("sequence"),
        r.getBoolean("archived"));
  }

  public Row find(Member m, UUID id, boolean write) {
    return query(
            m, " and a.id=:id " + (write ? " for update of a for share of c" : " for share of a"))
        .param("id", id)
        .query(Book::read)
        .optional()
        .orElseThrow(Failure::hidden);
  }

  public boolean can(Member m, String permission) {
    return m.role() != Role.STAFF
        || sql.sql("select ?=any(grants) from memberships where business_id=? and id=?")
            .params(permission, m.business(), m.membership())
            .query(Boolean.class)
            .single();
  }
}
