package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.shared.*;
import java.util.*;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "5m")
class ExportSchedule {
  @Bean
  LockProvider lockProvider(DataSource source) {
    return new JdbcTemplateLockProvider(
        JdbcTemplateLockProvider.Configuration.builder()
            .withJdbcTemplate(new JdbcTemplate(source))
            .usingDbTime()
            .build());
  }
}

@Component
public class ExportWorker {
  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final Vault vault;
  private final ObjectMapper json;
  private final PrivateFiles files;
  private final ReportAccess access;
  private final ExportWriter writer;

  ExportWorker(
      JdbcClient db,
      TransactionTemplate tx,
      Vault vault,
      ObjectMapper json,
      PrivateFiles files,
      ReportAccess access,
      ExportWriter writer) {
    this.db = db;
    this.tx = tx;
    this.vault = vault;
    this.json = json;
    this.files = files;
    this.access = access;
    this.writer = writer;
  }

  record Route(UUID tenant, UUID id) {}

  record Task(String payload, String format, boolean expired) {}

  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ExportWorker.class);

  @Scheduled(fixedDelayString = "${HD_EXPORT_INTERVAL_MS:1000}")
  @SchedulerLock(name = "report-exports")
  public void fetch() {
    var routes =
        db.sql(
                "select business_id,job_id from export_routes where wake_at<=now() order by wake_at"
                    + " limit 8")
            .query((r, i) -> new Route(r.getObject(1, UUID.class), r.getObject(2, UUID.class)))
            .list();
    for (var route : routes) {
      try {
        tx.executeWithoutResult(state -> execute(route));
      } catch (RuntimeException e) {
        log.warn("Export failure {} ({})", route.id(), e.getClass().getSimpleName());
        tx.executeWithoutResult(state -> retry(route));
      }
    }
  }

  private void execute(Route route) {
    UUID b = route.tenant(), id = route.id();
    access.bind(b);
    var task =
        db.sql(
                """
                select j.payload,j.format,j.expires_at<=now() as expired
                from export_jobs j join export_routes r on (r.business_id,r.job_id)=(j.business_id,j.id)
                join outbox o on o.business_id=j.business_id and o.object_id=j.id and o.topic='report.requested'
                where j.business_id=? and j.id=? and r.wake_at<=now() for update of r,j skip locked
                """)
            .params(b, id)
            .query((r, i) -> new Task(r.getString(1), r.getString(2), r.getBoolean(3)))
            .optional();
    if (task.isEmpty()) return;
    if (task.get().expired()) {
      files.delete(b, id);
      db.sql("update export_jobs set payload=null,state='CANCELLED' where business_id=? and id=?")
          .params(b, id)
          .update();
      db.sql("delete from export_routes where business_id=? and job_id=?").params(b, id).update();
    } else {
      var table =
          json.readValue(vault.open("input/" + id, task.get().payload()), Tabulation.Table.class);
      try {
        byte[] data = writer.write(table, ExportWriter.Format.valueOf(task.get().format()));
        files.put(
            b, id, vault.seal("file/" + b + "/" + id, Base64.getEncoder().encodeToString(data)));
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
      db.sql("update export_jobs set payload=null,state='READY' where business_id=? and id=?")
          .params(b, id)
          .update();
      deferUntilExpiry(b, id);
    }
    db.sql(
            "update outbox set completed_at=coalesce(completed_at,now()) where business_id=? and"
                + " object_id=? and topic='report.requested'")
        .params(b, id)
        .update();
  }

  private void deferUntilExpiry(UUID b, UUID id) {
    db.sql(
            "update export_routes r set wake_at=j.expires_at from export_jobs j where"
                + " r.business_id=? and r.job_id=? and"
                + " (j.business_id,j.id)=(r.business_id,r.job_id)")
        .params(b, id)
        .update();
  }

  private void retry(Route route) {
    UUID b = route.tenant(), id = route.id();
    access.bind(b);
    int attempts =
        db.sql(
                "update outbox set attempts=attempts+1 where business_id=? and object_id=? and"
                    + " topic='report.requested' returning attempts")
            .params(b, id)
            .query(Integer.class)
            .single();
    if (attempts >= 3
        && db.sql(
                    "update export_jobs set state='FAILED',payload=null where business_id=? and"
                        + " id=? and state='PENDING' and expires_at>now()")
                .params(b, id)
                .update()
            == 1) {
      db.sql(
              "update outbox set completed_at=now() where business_id=? and object_id=? and"
                  + " topic='report.requested'")
          .params(b, id)
          .update();
      deferUntilExpiry(b, id);
    } else
      db.sql(
              "update export_routes set wake_at=now()+least(300,?*3)*interval '1 second' where"
                  + " business_id=? and job_id=?")
          .params(attempts, b, id)
          .update();
  }
}
