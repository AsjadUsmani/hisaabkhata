package com.asjadusmani.hisaabdhara.shared;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

/** A duplicate insert waits on the original transaction. Failed commands never reserve a key. */
@Service
public class Once {
  private final JdbcClient sql;
  private final Vault vault;
  private final ObjectMapper json;

  Once(JdbcClient sql, Vault vault, ObjectMapper json) {
    this.sql = sql;
    this.vault = vault;
    this.json = json;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public <T> T run(
      UUID actor,
      UUID business,
      UUID key,
      String action,
      Object body,
      Class<T> type,
      Supplier<T> work) {
    String scope = actor + "/" + business + "/" + key;
    String hash = vault.digest(action + "\n" + json.writeValueAsString(body));
    int claimed =
        sql.sql(
                "insert into commands(actor,business_id,key,operation,fingerprint)"
                    + " values(?,?,?,?,?) on conflict do nothing")
            .params(actor, business, key, action, hash)
            .update();
    if (claimed == 0) {
      var record =
          sql.sql(
                  "select result from commands where actor=? and business_id=? and key=? and"
                      + " fingerprint=?")
              .params(actor, business, key, hash)
              .query(String.class)
              .optional()
              .orElseThrow(() -> new Failure(409, "IDEMPOTENCY_KEY_REUSED"));
      return json.readValue(vault.open(scope, record), type);
    }
    T result = work.get();
    sql.sql("update commands set result=? where actor=? and business_id=? and key=?")
        .params(vault.seal(scope, json.writeValueAsString(result)), actor, business, key)
        .update();
    return result;
  }
}
