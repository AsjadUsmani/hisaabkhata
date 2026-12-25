package com.asjadusmani.hisaabdhara.report;

import com.asjadusmani.hisaabdhara.report.Tabulation.Table;
import java.awt.Color;
import java.awt.Font;
import java.awt.font.*;
import java.awt.geom.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.apache.pdfbox.cos.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

@Component
class ExportWriter {
  enum Format {
    PDF("application/pdf"),
    CSV("text/csv;charset=UTF-8"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    final String mime;

    Format(String mime) {
      this.mime = mime;
    }
  }

  byte[] write(Table table, Format format) throws IOException {
    return switch (format) {
      case CSV -> csv(table);
      case XLSX -> excel(table);
      case PDF -> pdf(table);
    };
  }

  private static List<List<String>> all(Table t) {
    var data = new ArrayList<List<String>>();
    data.add(List.of("Business", t.business()));
    data.add(List.of("Report", t.title()));
    data.add(List.of("Period", t.dates()));
    data.add(t.header());
    data.addAll(t.rows());
    return data;
  }

  private static String clean(String text) {
    return text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ");
  }

  private static String csvCell(String raw) {
    String text = clean(raw);
    String significant = text.replaceFirst("^[\\s\\p{Z}\\p{Cf}]*", "");
    if (!significant.isEmpty()
        && "=+-@＝＋－＠".indexOf(significant.charAt(0)) >= 0
        && !significant.matches("-[0-9]+[.][0-9]{2}")) text = "'" + text;
    return "\"" + text.replace("\"", "\"\"") + "\"";
  }

  private static byte[] csv(Table table) {
    StringBuilder b = new StringBuilder("\uFEFF");
    for (var row : all(table))
      b.append(String.join(",", row.stream().map(ExportWriter::csvCell).toList())).append("\r\n");
    return b.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] excel(Table table) throws IOException {
    try (var book = new XSSFWorkbook();
        var bytes = new ByteArrayOutputStream()) {
      var sheet = book.createSheet("Hisaabdhara");
      sheet.createFreezePane(0, 4);
      var header = book.createCellStyle();
      var font = book.createFont();
      font.setBold(true);
      font.setColor(IndexedColors.WHITE.getIndex());
      header.setFont(font);
      header.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
      header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
      var amount = book.createCellStyle();
      amount.setAlignment(HorizontalAlignment.RIGHT);
      int index = 0;
      for (var values : all(table)) {
        var row = sheet.createRow(index);
        int column = 0;
        for (String value : values) {
          var cell = row.createCell(column, CellType.STRING);
          // Numeric strings preserve all the digits of a signed BIGINT in Excel.
          cell.setCellValue(clean(value));
          if (index == 3) cell.setCellStyle(header);
          else if (index > 3 && column >= 2) cell.setCellStyle(amount);
          column++;
        }
        index++;
      }
      for (int i = 0; i < table.header().size(); i++)
        sheet.setColumnWidth(i, 256 * (i == 1 ? 48 : i == 0 ? 35 : 28));
      book.write(bytes);
      return bytes.toByteArray();
    }
  }

  private static final Color INK = new Color(20, 43, 64), SOFT = new Color(237, 243, 246);

  private static Font typeface() throws IOException {
    try (var source =
            ExportWriter.class.getResourceAsStream("/fonts/NotoSansDevanagari.ttf.gz.b64");
        var stream =
            new GZIPInputStream(Base64.getMimeDecoder().wrap(Objects.requireNonNull(source)))) {
      return Font.createFont(Font.TRUETYPE_FONT, stream);
    } catch (java.awt.FontFormatException e) {
      throw new IOException(e);
    }
  }

  private record Text(Font font, PDFont regular, PDFont bold) {
    void draw(
        PDPageContentStream c,
        String raw,
        float x,
        float y,
        float max,
        float size,
        boolean right,
        boolean strong)
        throws IOException {
      String value = clean(raw);
      if (value.isBlank()) return;
      var face = strong ? bold : regular;
      if (value.chars().allMatch(n -> n >= 32 && n <= 126)) {
        float length = face.getStringWidth(value) / 1000f;
        float fitted = Math.min(size, max / length);
        c.beginText();
        c.setFont(face, fitted);
        c.newLineAtOffset(right ? x - length * fitted : x, y);
        c.showText(value);
        c.endText();
        return;
      }
      // Java's complex-script shaper resolves Indic conjuncts. Vector paths avoid
      // rasterising the page. ActualText preserves the original Unicode string.
      var layout =
          new TextLayout(value, font.deriveFont(size), new FontRenderContext(null, true, true));
      float scale = Math.min(1, max / layout.getAdvance());
      var tx = AffineTransform.getTranslateInstance(right ? x - layout.getAdvance() * scale : x, y);
      tx.scale(scale, -scale);
      var path = layout.getOutline(tx).getPathIterator(null);
      var dict = new COSDictionary();
      dict.setString(COSName.ACTUAL_TEXT, value);
      c.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(dict));
      float[] a = new float[6];
      float px = 0, py = 0;
      while (!path.isDone()) {
        switch (path.currentSegment(a)) {
          case PathIterator.SEG_MOVETO -> c.moveTo(px = a[0], py = a[1]);
          case PathIterator.SEG_LINETO -> c.lineTo(px = a[0], py = a[1]);
          case PathIterator.SEG_QUADTO -> {
            c.curveTo(
                (px + 2 * a[0]) / 3,
                (py + 2 * a[1]) / 3,
                (a[2] + 2 * a[0]) / 3,
                (a[3] + 2 * a[1]) / 3,
                a[2],
                a[3]);
            px = a[2];
            py = a[3];
          }
          case PathIterator.SEG_CUBICTO -> c.curveTo(a[0], a[1], a[2], a[3], px = a[4], py = a[5]);
          case PathIterator.SEG_CLOSE -> c.closePath();
        }
        path.next();
      }
      c.fill();
      c.endMarkedContent();
    }
  }

  private static byte[] pdf(Table t) throws IOException {
    try (var doc = new PDDocument();
        var bytes = new ByteArrayOutputStream()) {
      var text =
          new Text(
              typeface(),
              new PDType1Font(Standard14Fonts.FontName.HELVETICA),
              new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD));
      doc.getDocumentInformation().setTitle(t.title());
      int pages = Math.max(1, (t.rows().size() + 28) / 29);
      for (int page = 0; page < pages; page++) {
        var p = new PDPage(PDRectangle.A4);
        doc.addPage(p);
        try (var c = new PDPageContentStream(doc, p)) {
          c.setNonStrokingColor(INK);
          text.draw(c, "HISAABDHARA", 36, 801, 150, 10, false, true);
          text.draw(c, t.business(), 36, 764, 510, 21, false, true);
          text.draw(c, t.title(), 36, 737, 510, 14, false, true);
          text.draw(c, t.dates(), 36, 714, 510, 11, false, false);
          for (int i = -1; i < 29; i++) {
            int at = page * 29 + i;
            if (at >= t.rows().size()) break;
            var row = i < 0 ? t.header() : t.rows().get(at);
            float y = 678 - (i + 1) * 21;
            if (i < 0 || i % 2 == 0) {
              c.setNonStrokingColor(i < 0 ? INK : SOFT);
              c.addRect(32, y - 6, 530, 21);
              c.fill();
            }
            c.setNonStrokingColor(i < 0 ? Color.WHITE : INK);
            boolean statement = row.size() == 4;
            float[] offsets =
                statement ? new float[] {38, 117, 416, 555} : new float[] {38, 402, 555};
            float[] widths =
                statement ? new float[] {73, 155, 122, 134} : new float[] {300, 58, 144};
            for (int j = 0; j < row.size(); j++)
              text.draw(
                  c,
                  row.get(j),
                  offsets[j],
                  y,
                  widths[j],
                  10,
                  j >= (statement ? 2 : 1),
                  i < 0 || at == t.rows().size() - 1);
          }
          c.setNonStrokingColor(INK);
          text.draw(c, "Amounts in INR   /   Asia/Kolkata", 36, 32, 360, 9, false, false);
          text.draw(c, (page + 1) + " / " + pages, 555, 32, 70, 9, true, false);
        }
      }
      doc.save(bytes);
      return bytes.toByteArray();
    }
  }
}
