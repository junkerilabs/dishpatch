package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
 * The loyalty CSV exports (KAN-128): a header row, then one row per record, written to the response
 * as the rows are read, with Apache Commons CSV for quoting. At most {@value #MAX_ROWS} rows, the
 * newest or first in the list's order; narrow the filters for more.
 *
 * <p>A text cell that starts with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage
 * return gets a leading single quote, so a spreadsheet shows it as text instead of running it as a
 * formula (OWASP CSV injection). Numbers are written as numbers, so a negative number of points
 * stays a number.
 *
 * <p>The rows are written on Spring MVC's async thread after the controller returns, so the export
 * runs there in the tenant of the request.
 */
final class CsvExport {

  /** The most rows an export holds, as legacy allowed; the query reads no more. */
  static final int MAX_ROWS = LoyaltyLedgerReports.EXPORT_ROWS;

  /** The media type of every export. */
  static final String TEXT_CSV = "text/csv";

  private static final String FORMULA_STARTS = "=+-@\t\r";

  // RFC 4180: commas, quotes where needed, CRLF line ends.
  private static final CSVFormat FORMAT = CSVFormat.DEFAULT;

  private CsvExport() {}

  /**
   * The response for an export, named {@code loyalty-<name>-<date>.csv}.
   *
   * @param name what is exported, such as {@code transactions}
   * @param today the date in the file name
   * @param header the column names
   * @param rows writes the rows to the table it is given, in the request's tenant
   * @return the response, which streams the file
   */
  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  static ResponseEntity<StreamingResponseBody> response(
      String name, LocalDate today, List<String> header, Consumer<Table> rows) {
    UUID tenantId = TenantContext.require();
    StreamingResponseBody body =
        out -> {
          try (TenantContext.Scope scope = TenantContext.open(tenantId);
              Table table = new Table(out, header, MAX_ROWS)) {
            rows.accept(table);
          }
        };
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename("loyalty-%s-%s.csv".formatted(name, today))
                .build()
                .toString())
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
        && !text.isEmpty()
        && FORMULA_STARTS.indexOf(text.charAt(0)) >= 0) {
      return "'".concat(text.toString());
    }
    return value;
  }

  /** An open export: the header is written, and rows are added up to the limit. */
  static final class Table implements AutoCloseable {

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
    boolean add(Object... values) {
      if (rows >= limit) {
        return false;
      }
      print(Arrays.stream(values).map(CsvExport::cell).toArray());
      rows++;
      return true;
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
