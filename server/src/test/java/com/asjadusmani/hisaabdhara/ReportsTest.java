package com.asjadusmani.hisaabdhara;

import static org.junit.jupiter.api.Assertions.*;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;

class ReportsTest extends IntegrationSupport {
  Client owner;
  String root, account, accountId, credit;

  @BeforeEach
  void setup() throws Exception {
    owner = new Client();
    owner.register();
    root = "/businesses/" + owner.business();
    accountId =
        owner
            .post(
                root + "/customers",
                Map.of(
                    "profile",
                    Map.of("name", "=नवीन दुकान", "mobile", "+919876543210"),
                    "account",
                    Map.of("kind", "CUSTOMER")),
                201)
            .at("/accounts/0/id")
            .asString();
    account = root + "/accounts/" + accountId;
    credit =
        owner
            .post(
                account + "/entries",
                Map.of(
                    "type",
                    "YOU_GAVE",
                    "entryDate",
                    "2026-01-01",
                    "dueDate",
                    "2026-01-02",
                    "amountPaise",
                    "80000",
                    "note",
                    "sensitive",
                    "reference",
                    "SECRET"),
                201)
            .at("/entries/0/id")
            .asString();
  }

  String pay() throws Exception {
    return owner
        .post(
            account + "/entries",
            Map.of(
                "type",
                "YOU_GOT",
                "paymentMode",
                "UPI",
                "amountPaise",
                "50000",
                "entryDate",
                "2026-01-14"),
            201)
        .at("/entries/0/id")
        .asString();
  }

  JsonNode link(boolean pdf, boolean disputes) throws Exception {
    return owner.post(
        account + "/share-links",
        Map.of(
            "expiresAt",
            Instant.now().plusSeconds(600),
            "from",
            "2026-01-01",
            "to",
            "2026-01-31",
            "allowPdf",
            pdf,
            "allowDispute",
            disputes),
        201);
  }

  Client open(JsonNode link) throws Exception {
    Client c = new Client();
    c.statement =
        c.post("/public/sessions", Map.of("token", link.get("url").asString().split("#")[1]), 201)
            .get("linkId")
            .asString();
    return c;
  }

  @Test
  void totalsRemainStableWhenNewBackdatedReceiptsArrive() throws Exception {
    String path = root + "/reports/RECEIVE_PAY";
    var first = owner.get(path + "?from=2026-01-01&to=2026-01-31", 200);
    assertEquals("80000", first.at("/items/0/amountPaise").asString());
    pay();
    var snap = first.get("snapshot").asString();
    assertEquals(first, owner.get(path + "?snapshot=" + snap, 200));
    var details = owner.get(path + "/entries?snapshot=" + snap + "&drilldown=1", 200);
    assertEquals(1, details.get("items").size());
    assertEquals(credit, details.at("/items/0/entryId").asString());
    assertEquals("30000", owner.get(path, 200).at("/items/0/amountPaise").asString());
    assertEquals(
        "50000",
        owner.get(root + "/reports/COLLECTIONS_DAY", 200).at("/items/0/amountPaise").asString());
    owner.get("/businesses/" + owner.business() + "/reports/RECEIVE_PAY?snapshot=" + snap, 404);
    owner.get(path + "?snapshot=fake", 400);
  }

  @Test
  void ageingUsesOutstandingAmountsAtTheReportCutoff() throws Exception {
    pay();
    for (int n : new int[] {0, 30, 31, 60, 61, 90, 91}) {
      var age =
          owner.get(
              root + "/reports/AGEING?from=2026-01-01&to=" + LocalDate.of(2026, 1, 2).plusDays(n),
              200);
      int bucket = n <= 30 ? 2 : n <= 60 ? 3 : n <= 90 ? 4 : 5;
      assertEquals(
          n == 0 ? "80000" : "30000", age.at("/items/" + bucket + "/amountPaise").asString());
    }
  }

  @Test
  void publicSessionsCannotExpandScopeAndRevocationIsImmediate() throws Exception {
    var share = link(true, true);
    assertFalse(owner.get(account + "/share-links", 200).at("/items/0").has("url"));
    var c = open(share);
    var later = pay();
    c.get(account, 401);
    var page = c.get("/public/statement", 200);
    assertEquals(1, page.get("items").size());
    assertFalse(page.toString().contains("SECRET"));
    assertFalse(page.toString().contains("sensitive"));
    assertFalse(page.at("/items/0").has("actor"));
    c.post("/public/statement/disputes", Map.of("entryId", later, "reason", "Not shared"), 404);
    var command = UUID.randomUUID();
    var reason = Map.of("entryId", credit, "reason", "Wrong amount");
    var dispute = c.send("POST", "/public/statement/disputes", reason, command, 201);
    assertEquals(dispute, c.send("POST", "/public/statement/disputes", reason, command, 201));
    assertEquals(
        "Wrong amount", owner.get(root + "/disputes", 200).at("/items/0/reason").asString());
    owner.post(
        root + "/disputes/" + dispute.get("id").asString() + "/decisions",
        Map.of("decision", "RESOLVED", "reason", "Customer checked the bill"),
        200);
    assertEquals("30000", owner.get(account, 200).at("/balance/signedPaise").asString());
    owner.post(account + "/share-links/" + c.statement + "/revoke", null, 204);
    c.get("/public/statement", 404);
    c.post("/public/sessions", Map.of("token", share.get("url").asString().split("#")[1]), 404);
  }

  private String awaitJob(Client c, String path, boolean shared) throws Exception {
    for (int n = 0; n < 160; n++) {
      var job = c.get(path, 200);
      String status = (shared ? job.get("job") : job).get("status").asString();
      if (status.equals("READY"))
        return shared
            ? job.get("downloadPath").asString().substring(7)
            : c.post(path + "/downloads", null, 200).get("url").asString().substring(7);
      assertEquals("PENDING", status);
      Thread.sleep(125);
    }
    throw new AssertionError("Job timed out");
  }

  private byte[] file(Client c, String path, int status) throws Exception {
    var request =
        java.net.http.HttpRequest.newBuilder(
            java.net.URI.create("http://localhost:" + port + "/api/v1" + path));
    if (c.statement != null) request.header("X-Statement", c.statement);
    var response =
        c.http.send(request.GET().build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
    assertEquals(status, response.statusCode());
    if (status == 200)
      assertTrue(response.headers().firstValue("cache-control").orElse("").contains("no-store"));
    return response.body();
  }

  private String pdfText(byte[] data) throws Exception {
    try (var pdf = org.apache.pdfbox.Loader.loadPDF(data)) {
      return new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
    }
  }

  @Test
  void filesMatchScreenAcrossAllFormatsEvenAfterAnotherPayment() throws Exception {
    pay();
    var snapshot = owner.get(account + "/statement", 200);
    assertEquals("30000", snapshot.at("/summary/closingPaise").asString());
    pay();
    for (String format : List.of("CSV", "XLSX", "PDF")) {
      var body =
          Map.of(
              "report",
              "STATEMENT",
              "snapshot",
              snapshot.get("snapshot").asString(),
              "format",
              format,
              "filters",
              Map.of("accountId", accountId));
      String path =
          root + "/exports/" + owner.post(root + "/exports", body, 202).get("id").asString();
      file(owner, path + "/content", 404);
      var content = file(owner, awaitJob(owner, path, false), 200);
      if (format.equals("CSV")) {
        var csv = new String(content, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.contains("\"Closing\",\"\",\"300.00\""));
      } else if (format.equals("XLSX")) {
        try (var book =
            new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                new java.io.ByteArrayInputStream(content))) {
          var sheet = book.getSheetAt(0);
          var end = sheet.getRow(sheet.getLastRowNum()).getCell(3);
          assertEquals("300.00", end.getStringCellValue());
          assertTrue(sheet.getRow(1).getCell(1).getStringCellValue().contains("नवीन दुकान"));
        }
      } else {
        assertTrue(pdfText(content).contains("300.00"));
        java.nio.file.Files.write(java.nio.file.Path.of("target", "sample-statement.pdf"), content);
      }
    }
  }

  @Test
  void reportExportEscapesNamesAndUsesTheDisplayedCutoff() throws Exception {
    var view = owner.get(root + "/reports/TOP_DEBTORS", 200);
    pay();
    var spec =
        Map.of(
            "report",
            "TOP_DEBTORS",
            "snapshot",
            view.get("snapshot").asString(),
            "format",
            "CSV",
            "filters",
            Map.of());
    var job = root + "/exports/" + owner.post(root + "/exports", spec, 202).get("id").asString();
    String rows =
        new String(
            file(owner, awaitJob(owner, job, false), 200), java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(rows.contains("'=नवीन दुकान"));
    assertTrue(rows.contains("800.00"));
    assertFalse(rows.contains("300.00"));
  }

  @Test
  void mediatedPublicFilesRecheckRevocationAndDenyOtherLinks() throws Exception {
    Client c = open(link(true, false));
    String pdf = "/public/statement/pdf";
    c.post("/public/statement/disputes", Map.of("entryId", credit, "reason", "Disallowed"), 403);
    String job = pdf + "/" + c.post(pdf, null, 202).get("id").asString();
    var download = awaitJob(c, job, true);
    var text = pdfText(file(c, download, 200));
    assertTrue(text.contains("800.00"));
    assertFalse(text.contains("SECRET"));
    Client another = open(link(true, true));
    another.get(job, 404);
    file(another, download, 404);
    Client restricted = open(link(false, false));
    restricted.post(pdf, null, 403);
    owner.post(account + "/share-links/" + c.statement + "/revoke", null, 204);
    file(c, download, 404);
  }

  @Test
  void expiredLinksAndOutdatedPreviewsFailClosed() throws Exception {
    var old = owner.get(account + "/statement", 200);
    pay();
    owner.post(
        account + "/share-links",
        Map.of(
            "expiresAt",
            Instant.now().plusSeconds(600),
            "from",
            "2026-01-01",
            "to",
            "2026-01-31",
            "allowPdf",
            true,
            "allowDispute",
            true,
            "snapshot",
            old.get("snapshot").asString()),
        409);
    var data = link(true, true);
    var reader = open(data);
    var original = reader.statement;
    reader.statement = UUID.randomUUID().toString();
    reader.get("/public/statement", 404);
    reader.statement = original;
    try (var c = db.getConnection()) {
      c.setAutoCommit(false);
      try (var bind = c.prepareStatement("select set_config('hd.business',?,true)")) {
        bind.setString(1, root.substring("/businesses/".length()));
        bind.execute();
      }
      try (var expire =
          c.prepareStatement(
              "update share_sessions set expires_at=now()-interval '1 second' where link_id=?")) {
        expire.setObject(1, UUID.fromString(original));
        assertEquals(1, expire.executeUpdate());
      }
      c.commit();
    }
    reader.get("/public/statement", 404);
  }

  @Test
  void eachBusinessReportSupportsDrilldownAndNetsReversedReceipts() throws Exception {
    String receipt = pay();
    String supplier =
        root
            + "/accounts/"
            + owner
                .post(
                    root + "/customers",
                    Map.of(
                        "profile",
                        Map.of("name", "Supply depot", "mobile", "+919876543219"),
                        "account",
                        Map.of("kind", "SUPPLIER")),
                    201)
                .at("/accounts/0/id")
                .asString();
    owner.post(
        supplier + "/entries",
        Map.of("type", "BOUGHT_ON_CREDIT", "amountPaise", "90000", "entryDate", "2026-01-02"),
        201);
    owner.post(
        supplier + "/entries",
        Map.of(
            "type",
            "YOU_PAID",
            "amountPaise",
            "32575",
            "entryDate",
            "2026-01-14",
            "paymentMode",
            "CASH"),
        201);
    var expected =
        Map.of(
            "RECEIVE_PAY",
            List.of("30000", "57425", "0", "0"),
            "STAFF_ACTIVITY",
            List.of("30000", "57425"),
            "CASH_FLOW",
            List.of("17425"),
            "PAYMENT_MODES",
            List.of("32575", "50000"),
            "COLLECTIONS_DAY",
            List.of("50000"),
            "COLLECTIONS_MONTH",
            List.of("50000"),
            "TOP_DEBTORS",
            List.of("30000"),
            "AGEING",
            List.of("0", "0", "30000", "0", "0", "0"));
    for (var spec : expected.entrySet()) {
      var route = root + "/reports/" + spec.getKey();
      var view = owner.get(route + "?from=2026-01-01&to=2026-01-31", 200);
      var rows = view.get("items");
      assertEquals(spec.getValue().size(), rows.size(), route);
      for (int i = 0; i < rows.size(); i++) {
        var group = rows.get(i);
        var amount = group.get("amountPaise").asString();
        assertEquals(spec.getValue().get(i), amount, route);
        String url =
            route
                + "/entries?snapshot="
                + view.get("snapshot").asString()
                + "&drilldown="
                + java.net.URLEncoder.encode(
                    group.get("drilldown").asString(), java.nio.charset.StandardCharsets.UTF_8);
        long total = 0;
        int count = 0;
        String cursor = "0";
        while (cursor != null) {
          var page = owner.get(url + "&limit=1&cursor=" + cursor, 200);
          for (var entry : page.get("items")) {
            total += Long.parseLong(entry.get("contributionPaise").asString());
            count++;
          }
          cursor = page.has("nextCursor") ? page.get("nextCursor").asString() : null;
        }
        assertEquals(amount, "" + total, route);
        assertEquals(group.get("count").asInt(), count, route);
      }
    }
    owner.post(
        account + "/entries/" + receipt + "/reversals",
        Map.of("reason", "Bank rejected receipt", "entryDate", "2026-01-15"),
        201);
    assertEquals(
        "0",
        owner.get(root + "/reports/COLLECTIONS_MONTH", 200).at("/items/0/amountPaise").asString());
    assertEquals(
        "80000",
        owner.get(root + "/reports/RECEIVE_PAY", 200).at("/items/0/amountPaise").asString());
  }
}
