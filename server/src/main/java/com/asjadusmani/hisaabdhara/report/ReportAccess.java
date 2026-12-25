package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.business.Scope.*;
import com.asjadusmani.hisaabdhara.shared.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class ReportAccess {
  private final JdbcClient db;
  private final Vault vault;

  ReportAccess(JdbcClient db, Vault vault) {
    this.db = db;
    this.vault = vault;
  }

  public record Rights(boolean reports, boolean exports) {}

  public Rights rights(Member m) {
    return db.sql(
            "select role='OWNER' or 'VIEW_TOTALS'=any(grants),role='OWNER' or 'EXPORT'=any(grants)"
                + " from memberships where business_id=? and id=? and active")
        .params(m.business(), m.membership())
        .query((r, i) -> new Rights(r.getBoolean(1), r.getBoolean(2)))
        .optional()
        .orElseThrow(Failure::hidden);
  }

  public String stamp(Member m) {
    String visibility =
        m.role() == Role.STAFF
            ? db.sql(
                    "select coalesce(string_agg(account_id::text,',' order by account_id),'') from"
                        + " account_access where business_id=? and membership_id=? and assigned")
                .params(m.business(), m.membership())
                .query(String.class)
                .single()
            : "all";
    return vault.digest(m.business() + "/" + m.membership() + "/" + m.role() + "/" + visibility);
  }

  public String name(UUID tenant) {
    return db.sql("select name from businesses where id=?")
        .param(tenant)
        .query(String.class)
        .single();
  }

  public void bind(UUID tenant) {
    db.sql("select set_config('hd.business',?,true)").param(tenant.toString()).query().singleRow();
  }
}
