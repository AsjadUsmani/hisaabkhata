package com.asjadusmani.hisaabdhara.business;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.shared.*;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class Scope {
  public enum Role {
    OWNER,
    MANAGER,
    STAFF
  }

  public record Member(UUID business, UUID user, UUID membership, Role role) {
    public void owner() {
      if (role != Role.OWNER) throw Failure.denied();
    }

    public void manage() {
      if (role == Role.STAFF) throw Failure.denied();
    }
  }

  private final JdbcClient sql;

  public Scope(JdbcClient sql) {
    this.sql = sql;
  }

  void bind(Actor actor, UUID business) {
    sql.sql("select set_config('hd.actor',?,true),set_config('hd.business',?,true)")
        .params(actor.id().toString(), business.toString())
        .query()
        .singleRow();
  }

  public Member require(Actor actor, UUID business) {
    bind(actor, business);
    return sql.sql(
            "select id,role from memberships where user_id=? and business_id=? and active for"
                + " share")
        .params(actor.id(), business)
        .query(
            (rs, i) ->
                new Member(
                    business,
                    actor.id(),
                    rs.getObject(1, UUID.class),
                    Role.valueOf(rs.getString(2))))
        .optional()
        .orElseThrow(Failure::hidden);
  }

  public void audit(Member actor, String action, UUID subject) {
    sql.sql("insert into audit_logs(business_id,actor_id,action,object_id) values(?,?,?,?)")
        .params(actor.business(), actor.user(), action, subject)
        .update();
  }
}
