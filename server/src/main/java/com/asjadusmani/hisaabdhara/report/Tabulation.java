package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.ledger.*;
import com.asjadusmani.hisaabdhara.shared.*;
import java.math.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class Tabulation {
  record Table(
      String business, String title, String dates, List<String> header, List<List<String>> rows) {}

  private final Statements statements;
  private final ReportAccess access;

  Tabulation(Statements statements, ReportAccess access) {
    this.statements = statements;
    this.access = access;
  }

  static String money(String paise) {
    return new BigDecimal(new BigInteger(paise), 2).toPlainString();
  }

  static String words(String type) {
    String text = type.toLowerCase(Locale.ROOT).replace('_', ' ');
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  static String dates(PeriodFilter range) {
    return (range.from().getYear() == 1 ? "Beginning" : range.from().toString())
        + " to "
        + range.to();
  }

  private void capacity(int rows) {
    if (rows > 10000) throw new Failure(422, "NARROW_EXPORT");
  }

  Table report(UUID business, Reports.Result result) {
    var spec = result.spec();
    capacity(result.rows().size());
    var rows =
        result.rows().stream()
            .map(row -> List.of(row.label(), "" + row.count(), money(row.amountPaise())))
            .toList();
    return new Table(
        access.name(business),
        words(spec.type().name()),
        dates(new PeriodFilter(spec.from(), spec.to())),
        List.of("Group", "Entries", "Amount (INR)"),
        rows);
  }

  Table statement(
      UUID business,
      UUID account,
      long ceiling,
      PeriodFilter range,
      Journal.Mode mode,
      UUID staff,
      String customer,
      boolean supplier) {
    var rows = new ArrayList<List<String>>();
    int cursor = 0;
    Statements.Summary summary;
    do {
      var page = statements.read(business, account, ceiling, range, cursor, 100, mode, staff);
      summary = page.summary();
      for (var e : page.items()) {
        var label = words(e.type()) + (e.paymentMode() == null ? "" : " (" + e.paymentMode() + ")");
        rows.add(
            List.of(
                "" + e.entryDate(), label, money(e.deltaPaise()), money(e.runningBalancePaise())));
      }
      capacity(rows.size());
      if (page.nextCursor() == null) break;
      cursor = Integer.parseInt(page.nextCursor());
    } while (true);
    Collections.reverse(rows);
    rows.addFirst(List.of("", "Opening", "", money(summary.openingPaise())));
    rows.add(
        List.of("", supplier ? "Bought on credit" : "You gave", money(summary.givenPaise()), ""));
    rows.add(List.of("", supplier ? "You paid" : "You got", money(summary.gotPaise()), ""));
    rows.add(List.of("", "Adjustments", money(summary.adjustmentsPaise()), ""));
    if (!summary.excludedNetPaise().equals("0"))
      rows.add(List.of("", "Excluded movements", money(summary.excludedNetPaise()), ""));
    BigInteger end = new BigInteger(summary.closingPaise());
    rows.add(
        List.of(
            "",
            "Closing" + (end.signum() < 0 ? " (advance)" : ""),
            "",
            money(summary.closingPaise())));
    return new Table(
        access.name(business),
        (supplier ? "Supplier" : "Customer")
            + " statement"
            + (customer == null ? "" : " · " + customer),
        dates(range) + (mode == null ? "" : " · " + mode),
        List.of("Date", "Entry", "Change (INR)", "Balance (INR)"),
        rows);
  }
}
