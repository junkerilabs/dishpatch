package dev.manish.dishpatch.shared.web;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import org.dhatim.fastexcel.Workbook;
import org.dhatim.fastexcel.Worksheet;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Excel exports (KAN-512): one sheet with a header row, then one row per record, written to the
 * response as it goes, with fastexcel for the format. Numbers, days and times are written as such,
 * so Excel adds them up and sorts them. A text stays a text, whatever it starts with: a formula is
 * another kind of cell, which this never writes.
 */
public final class ExcelExport {

  /** The media type of every export. */
  public static final String XLSX =
      "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

  /** Writes out the rows so far after this many, so a long file never waits in memory. */
  private static final int ROWS_AT_ONCE = 500;

  private static final int NARROWEST = 12;
  private static final int WIDEST = 40;

  private ExcelExport() {}

  /**
   * The response for an export.
   *
   * @param fileName the name the browser saves the file as
   * @param sheetName the name on the sheet's tab
   * @param header the column names
   * @param rows the cells of each row, in the header's order; null for an empty one
   * @return the response, which streams the file
   */
  public static ResponseEntity<StreamingResponseBody> response(
      String fileName, String sheetName, List<String> header, List<List<Object>> rows) {
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(XLSX))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(fileName).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(out -> {
          try (Workbook book = new Workbook(out, "Heyord", "1.0")) {
            write(book.newWorksheet(sheetName), header, rows);
          }
        });
  }

  private static void write(Worksheet sheet, List<String> header, List<List<Object>> rows)
      throws IOException {
    for (int column = 0; column < header.size(); column++) {
      sheet.value(0, column, header.get(column));
      sheet.style(0, column).bold().set();
      sheet.width(column, width(column, header, rows));
    }
    sheet.freezePane(0, 1);
    int at = 1;
    for (List<Object> row : rows) {
      for (int column = 0; column < row.size(); column++) {
        put(sheet, at, column, row.get(column));
      }
      if (at % ROWS_AT_ONCE == 0) {
        sheet.flush();
      }
      at++;
    }
  }

  private static void put(Worksheet sheet, int row, int column, Object value) {
    switch (value) {
      case null -> {
        // An empty cell.
      }
      case BigDecimal number -> {
        sheet.value(row, column, number);
        sheet.style(row, column).format("0.00").set();
      }
      case Number number -> sheet.value(row, column, number);
      case LocalDate day -> {
        sheet.value(row, column, day);
        sheet.style(row, column).format("yyyy-mm-dd").set();
      }
      case LocalDateTime time -> {
        sheet.value(row, column, time);
        sheet.style(row, column).format("yyyy-mm-dd hh:mm").set();
      }
      default -> sheet.value(row, column, value.toString());
    }
  }

  /** As wide as its longest text, within reason. Days and times are as long as they read. */
  private static int width(int column, List<String> header, List<List<Object>> rows) {
    int longest =
        rows.stream()
            .map(row -> row.get(column))
            .mapToInt(value -> value == null ? 0 : String.format(Locale.ROOT, "%s", value).length())
            .max()
            .orElse(0);
    return Math.clamp(Math.max(longest, header.get(column).length()) + 2L, NARROWEST, WIDEST);
  }
}
