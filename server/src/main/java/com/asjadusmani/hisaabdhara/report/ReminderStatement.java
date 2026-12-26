package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.ledger.PeriodFilter;
import com.asjadusmani.hisaabdhara.shared.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class ReminderStatement {
  private final Shares shares;
  private final ExportWriter writer;
  private final Tabulation tables;
  private final Clock clock;

  ReminderStatement(Shares shares, ExportWriter writer, Tabulation tables, Clock clock) {
    this.shares = shares;
    this.writer = writer;
    this.tables = tables;
    this.clock = clock;
  }

  public record Link(UUID id, String url, String pdf) {}

  public Link issue(Scope.Member m, UUID account, long ceiling, boolean pdf) {
    var range = new PeriodFilter(LocalDate.of(1, 1, 1), LocalDate.now(clock));
    String encoded = null;
    if (pdf)
      try {
        byte[] data =
            writer.write(
                tables.statement(m.business(), account, ceiling, range, null, null, null, false),
                ExportWriter.Format.PDF);
        if (data.length > 5 * 1024 * 1024) throw new Failure(422, "NARROW_EXPORT");
        encoded = Base64.getEncoder().encodeToString(data);
      } catch (java.io.IOException ex) {
        throw new Failure(503, "FILE_UNAVAILABLE");
      }
    var result =
        shares.create(
            new com.asjadusmani.hisaabdhara.auth.Actor(m.user(), null, false),
            m.business(),
            account,
            UUID.randomUUID(),
            new Shares.Request(
                range.from(),
                range.to(),
                clock.instant().plus(Duration.ofDays(7)),
                "" + ceiling,
                true,
                true,
                true));
    return new Link(result.id(), result.url(), encoded);
  }
}
