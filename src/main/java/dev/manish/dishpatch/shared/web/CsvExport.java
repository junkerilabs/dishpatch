package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.commons.csv.CSVFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * CSV exports (KAN-128, KAN-211): a header row, then one row per record, written to the response as
 * the rows are read, with Apache Commons CSV for quoting. Each export sets its own row limit.
 *
 * <p>A text cell that starts with {@code =}, {@code +}, {@code -} or {@code @}, spaces before it or
 * not, or with a tab or a line break gets a leading single quote, so a spreadsheet shows it as text
 * instead of running it as a formula (OWASP CSV injection). Numbers are written as numbers, so a
 * negative number of points stays a number.
 *
 * <p>The rows are written on Spring MVC's async thread after the controller returns, so the export
 * runs there in the tenant of the request. A platform operator's export, which spans restaurants,
 * runs in none.
 */
public final class CsvExport {

  /** The media type of every export. */
  public static final String TEXT_CSV = "text/csv";

  private static final String FORMULA_STARTS = "=+-@\t\r\n";

  // RFC 4180: commas, quotes where needed, CRLF line ends.
  private static final CSVFormat FORMAT = CSVFormat.DEFAULT;

  private CsvExport() {}

  /**
   * The response for an export.
   *
   * @param fileName the name the browser saves the file as
   * @param maxRows the most rows the file holds; rows past it are left out
   * @param header the column names
   * @param rows writes the rows to the table it is given, in the request's tenant
   * @return the response, which streams the file
   */
  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public static ResponseEntity<StreamingResponseBody> response(
      String fileName, int maxRows, List<String> header, Consumer<Table> rows) {
    UUID tenantId = TenantContext.require();
    return stream(
        fileName,
        out -> {
          try (TenantContext.Scope scope = TenantContext.open(tenantId);
              Table table = new Table(out, header, maxRows)) {
            rows.accept(table);
          }
        });
  }

  /**
   * The response for a platform operator's export, which spans restaurants and so runs in none.
   *
   * @param fileName the name the browser saves the file as
   * @param maxRows the most rows the file holds; rows past it are left out
   * @param header the column names
   * @param rows writes the rows to the table it is given
   * @return the response, which streams the file
   */
  public static ResponseEntity<StreamingResponseBody> platformResponse(
      String fileName, int maxRows, List<String> header, Consumer<Table> rows) {
    return stream(
        fileName,
        out -> {
          try (Table table = new Table(out, header, maxRows)) {
            rows.accept(table);
          }
        });
  }

  private static ResponseEntity<StreamingResponseBody> stream(
      String fileName, StreamingResponseBody body) {
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(fileName).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(body);
  }

  /**
   * A cell as it is written: a text that could start a formula gets a leading quote; anything else
   * is written as it is, and {@code null} as an empty cell.
   *
   * @param value the value
   * @return the cell
   */
  static Object cell(Object value) {
    if (value instanceof CharSequence text
        && (startsFormula(text.toString()) || startsFormula(text.toString().strip()))) {
      return "'".concat(text.toString());
    }
    return value;
  }

  /** Asked with and without the spaces before it, since a spreadsheet may trim them (KAN-281). */
  private static boolean startsFormula(String text) {
    return !text.isEmpty() && FORMULA_STARTS.indexOf(text.charAt(0)) >= 0;
  }

  /** An open export: the header is written, and rows are added up to the limit. */
  public static final class Table implements AutoCloseable {

    private final Writer writer;
    private final int limit;
    private int rows;

    /**
     * Opens the table and writes its header.
     *
     * @param out where the file goes
     * @param header the column names
     * @param limit the most rows it takes
     */
    Table(OutputStream out, List<String> header, int limit) {
      this.writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
      this.limit = limit;
      print(header.toArray());
    }

    /**
     * Adds a row, unless the table is full.
     *
     * @param values the cells, in the header's order
     * @return true when the row was added, false once the limit is reached
     */
    public boolean add(Object... values) {
      if (rows >= limit) {
        return false;
      }
      print(Arrays.stream(values).map(CsvExport::cell).toArray());
      rows++;
      return true;
    }

    /**
     * Adds a last line that is not a record, such as that rows were left out.
     *
     * @param text the line, in the first column
     */
    public void note(String text) {
      print(new Object[] {cell(text)});
    }

    /**
     * Writes out what is buffered; the response closes the stream.
     *
     * @throws IOException when the client went away
     */
    @Override
    public void close() throws IOException {
      writer.flush();
    }

    private void print(Object[] values) {
      try {
        FORMAT.printRecord(writer, values);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }
}
