package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.auth.Actor;
import com.asjadusmani.hisaabdhara.business.Scope;
import com.asjadusmani.hisaabdhara.business.Scope.Member;
import com.asjadusmani.hisaabdhara.customer.Book;
import com.asjadusmani.hisaabdhara.ledger.*;
import com.asjadusmani.hisaabdhara.report.ExportWriter.Format;
import com.asjadusmani.hisaabdhara.shared.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Exports {
  private static final String ROOT = "/businesses/{businessId}/exports",
      PDF = "/public/statement/pdf";
  private final ReportAccess policy;
  private final ShareAccess sessions;
  private final Scope scope;
  private final Book book;
  private final Reports reports;
  private final Tabulation tables;
  private final JdbcClient db;
  private final Vault vault;
  private final ObjectMapper json;
  private final Once once;
  private final Clock clock;
  private final PrivateFiles files;
  private final boolean secure;

  Exports(
      ReportAccess policy,
      ShareAccess sessions,
      Scope scope,
      Book book,
      Reports reports,
      Tabulation tables,
      JdbcClient db,
      Vault vault,
      ObjectMapper json,
      Once once,
      Clock clock,
      PrivateFiles files,
      @Value("${hd.origin}") String origin) {
    this.policy = policy;
    this.sessions = sessions;
    this.scope = scope;
    this.book = book;
    this.reports = reports;
    this.tables = tables;
    this.db = db;
    this.vault = vault;
    this.json = json;
    this.once = once;
    this.clock = clock;
    this.files = files;
    secure = origin.startsWith("https://");
  }

  record Filter(
      UUID accountId,
      LocalDate from,
      LocalDate to,
      PeriodFilter.Preset preset,
      Journal.Mode mode,
      UUID staffId) {}

  record Request(
      @NotNull Reports.Type report,
      @NotNull Format format,
      @NotNull Filter filters,
      @NotBlank @Size(max = 16000) String snapshot) {}

  record Job(UUID id, String status) {}

  record Row(Job job, Format format, UUID requester, UUID link, UUID account, String stamp) {}

  record Download(String url, Instant expiresAt) {}

  record PublicPdf(Job job, String downloadPath) {}

  @PostMapping(ROOT)
  @ResponseStatus(HttpStatus.ACCEPTED)
  Job create(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Request request) {
    var m = scope.require(a, businessId);
    var rights = policy.rights(m);
    if (!rights.exports()) throw Failure.denied();
    var f = request.filters();
    boolean statement = request.report() == Reports.Type.STATEMENT;
    if (statement != (f.accountId() != null)) throw new Failure(400, "INVALID_INPUT");
    if (!statement && !rights.reports()) throw Failure.denied();
    var account = statement ? book.find(m, f.accountId(), false) : null;
    return once.run(
        a.id(),
        businessId,
        key,
        "export",
        request,
        Job.class,
        () -> {
          sessions.throttle("exports", m.membership().toString(), 18);
          Tabulation.Table table;
          if (statement) {
            long seq = Paise.of(request.snapshot(), false);
            if (seq > account.sequence()) throw new Failure(400, "INVALID_SNAPSHOT");
            var period = PeriodFilter.of(f.preset(), f.from(), f.to(), LocalDate.now(clock));
            table =
                tables.statement(
                    businessId,
                    f.accountId(),
                    seq,
                    period,
                    f.mode(),
                    f.staffId(),
                    account.account().displayName(),
                    account.account().settings().kind() == Book.Kind.SUPPLIER);
          } else {
            if (!f.equals(new Filter(null, null, null, null, null, null)))
              throw new Failure(400, "INVALID_INPUT");
            table =
                tables.report(businessId, reports.export(m, request.report(), request.snapshot()));
          }
          Job job =
              enqueue(
                  businessId,
                  m.membership(),
                  null,
                  f.accountId(),
                  key,
                  policy.stamp(m),
                  request.format(),
                  table);
          scope.audit(m, "EXPORT_REQUESTED", job.id());
          return job;
        });
  }

  private Job enqueue(
      UUID b,
      UUID requester,
      UUID link,
      UUID account,
      UUID key,
      String stamp,
      Format format,
      Tabulation.Table table) {
    UUID id = UUID.randomUUID();
    int inserted =
        db.sql(
                """
                insert into export_jobs(business_id,id,requester,link_id,account_id,command_id,permissions,format,payload,expires_at)
                values(?,?,?,?,?,?,?,?,?,now()+interval '30 minutes') on conflict(business_id,link_id,command_id) do nothing
                """)
            .params(
                b,
                id,
                requester,
                link,
                account,
                key,
                stamp,
                format.name(),
                vault.seal("input/" + id, json.writeValueAsString(table)))
            .update();
    if (inserted == 0)
      return db.sql(
              "select id,state from export_jobs where business_id=? and link_id=? and command_id=?")
          .params(b, link, key)
          .query((r, i) -> new Job(r.getObject(1, UUID.class), r.getString(2)))
          .single();
    db.sql(
            "insert into outbox(business_id,topic,event_key,object_id)"
                + " values(?,'report.requested',?,?)")
        .params(b, id.toString(), id)
        .update();
    db.sql("insert into export_routes(business_id,job_id) values(?,?)").params(b, id).update();
    return new Job(id, "PENDING");
  }

  private Row read(UUID b, UUID id) {
    return db.sql("select * from export_jobs where business_id=? and id=? and expires_at>now()")
        .params(b, id)
        .query(
            (r, i) ->
                new Row(
                    new Job(id, r.getString("state")),
                    Format.valueOf(r.getString("format")),
                    r.getObject("requester", UUID.class),
                    r.getObject("link_id", UUID.class),
                    r.getObject("account_id", UUID.class),
                    r.getString("permissions")))
        .optional()
        .orElseThrow(Failure::hidden);
  }

  private Row authorised(Member m, UUID jobId) {
    var row = read(m.business(), jobId);
    if (!m.membership().equals(row.requester())) throw Failure.hidden();
    var rights = policy.rights(m);
    if (!rights.exports()
        || row.account() == null && !rights.reports()
        || !policy.stamp(m).equals(row.stamp())) throw Failure.denied();
    if (row.account() != null) book.find(m, row.account(), false);
    return row;
  }

  @GetMapping(ROOT + "/{jobId}")
  Job status(
      @AuthenticationPrincipal Actor a, @PathVariable UUID businessId, @PathVariable UUID jobId) {
    return authorised(scope.require(a, businessId), jobId).job();
  }

  private void ready(Row row) {
    if (!row.job().status().equals("READY")) throw new Failure(409, "FILE_UNAVAILABLE");
  }

  @PostMapping(ROOT + "/{jobId}/downloads")
  Download ticket(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID jobId,
      @RequestHeader("Idempotency-Key") UUID key,
      HttpServletResponse res) {
    var m = scope.require(a, businessId);
    ready(authorised(m, jobId));
    var path = "/api/v1/businesses/" + businessId + "/exports/" + jobId + "/content";
    var grant =
        once.run(
            a.id(),
            businessId,
            key,
            "ticket/" + a.deviceId(),
            jobId,
            Download.class,
            () -> new Download(path, clock.instant().plusSeconds(60)));
    String nonce =
        vault.seal("download/" + a.deviceId() + "/" + jobId, grant.expiresAt().toString());
    res.addHeader(
        "Set-Cookie",
        ResponseCookie.from("hd_file", nonce)
            .path(path)
            .secure(secure)
            .httpOnly(true)
            .sameSite("Strict")
            .maxAge(Duration.ofSeconds(60))
            .build()
            .toString());
    return grant;
  }

  @GetMapping(ROOT + "/{jobId}/content")
  ResponseEntity<byte[]> download(
      @AuthenticationPrincipal Actor a,
      @PathVariable UUID businessId,
      @PathVariable UUID jobId,
      @CookieValue(value = "hd_file", required = false) String nonce) {
    var m = scope.require(a, businessId);
    var row = authorised(m, jobId);
    if (nonce == null) throw Failure.hidden();
    try {
      if (!Instant.parse(vault.open("download/" + a.deviceId() + "/" + jobId, nonce))
          .isAfter(clock.instant())) throw Failure.hidden();
    } catch (RuntimeException e) {
      throw Failure.hidden();
    }
    scope.audit(m, "EXPORT_DOWNLOADED", jobId);
    return send(businessId, row);
  }

  private ResponseEntity<byte[]> send(UUID tenant, Row row) {
    ready(row);
    var id = row.job().id();
    byte[] bytes;
    try {
      bytes =
          Base64.getDecoder()
              .decode(vault.open("file/" + tenant + "/" + id, files.read(tenant, id)));
    } catch (RuntimeException ex) {
      throw new Failure(503, "FILE_UNAVAILABLE");
    }
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.parseMediaType(row.format().mime))
        .header(
            "Content-Disposition",
            "attachment; filename=\"Hisaabdhara-"
                + id
                + "."
                + row.format().name().toLowerCase(Locale.ROOT)
                + "\"")
        .body(bytes);
  }

  @PostMapping(PDF)
  @ResponseStatus(HttpStatus.ACCEPTED)
  Job request(HttpServletRequest req, @RequestHeader("Idempotency-Key") UUID key) {
    var link = sessions.require(req);
    if (!link.pdf()) throw Failure.denied();
    sessions.throttle("pdf", link.id().toString(), 6);
    var table =
        tables.statement(
            link.business(),
            link.account(),
            link.ceiling(),
            link.range(),
            null,
            null,
            null,
            link.supplier());
    return enqueue(link.business(), null, link.id(), link.account(), key, null, Format.PDF, table);
  }

  private Row shared(ShareAccess.Link link, UUID job) {
    var row = read(link.business(), job);
    if (!link.pdf()
        || !link.id().equals(row.link())
        || !link.account().equals(row.account())
        || row.format() != Format.PDF) throw Failure.hidden();
    return row;
  }

  @GetMapping(PDF + "/{jobId}")
  PublicPdf publicStatus(HttpServletRequest req, @PathVariable UUID jobId) {
    var row = shared(sessions.require(req), jobId);
    return new PublicPdf(
        row.job(),
        row.job().status().equals("READY") ? "/api/v1" + PDF + "/" + jobId + "/content" : null);
  }

  @GetMapping(PDF + "/{jobId}/content")
  ResponseEntity<byte[]> publicContent(HttpServletRequest req, @PathVariable UUID jobId) {
    var link = sessions.require(req);
    return send(link.business(), shared(link, jobId));
  }
}
