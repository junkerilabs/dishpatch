package dev.manish.dishpatch.shared.web;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Streams rows to the caller as a CSV file, written by Apache Commons CSV.
 *
 * <p>A text cell that starts with {@code =}, {@code +}, {@code -}, {@code @}, a tab or a carriage
 * return gets a leading apostrophe, so a spreadsheet shows it as text instead of running it as a
 * formula (OWASP CSV injection). Numbers, times and ids are written as they are.
 */
public final class CsvExport {

  /** The CSV media type, UTF-8. */
  public static final MediaType TEXT_CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

  private static final String FORMULA_STARTS = "=+-@\t\r";

  private CsvExport() {}

  /**
   * A download of the rows under a header, streamed as it is written.
   *
   * @param fileName the name the browser saves the file as
   * @param header the column names
   * @param rows the rows, each with one value per column; null writes an empty cell
   * @return the response
   */
  public static ResponseEntity<StreamingResponseBody> download(
      String fileName, List<String> header, List<? extends List<?>> rows) {
    StreamingResponseBody body =
        // Closing the printer flushes the writer and ends the response.
        out -> write(new OutputStreamWriter(out, StandardCharsets.UTF_8), header, rows);
    return ResponseEntity.ok()
        .contentType(TEXT_CSV)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(fileName).build().toString())
        .body(body);
  }

  /**
   * Writes the rows under a header, then closes the writer.
   *
   * @param writer where to write
   * @param header the column names
   * @param rows the rows
   * @throws IOException if the writer fails
   */
  static void write(Writer writer, List<String> header, List<? extends List<?>> rows)
      throws IOException {
    CSVFormat format = CSVFormat.RFC4180.builder().setHeader(header.toArray(String[]::new)).get();
    try (CSVPrinter printer = new CSVPrinter(writer, format)) {
      for (List<?> row : rows) {
        List<Object> cells = new ArrayList<>(row.size());
        for (Object cell : row) {
          cells.add(safe(cell));
        }
        printer.printRecord(cells);
      }
    }
  }

  /**
   * A cell a spreadsheet will not run as a formula.
   *
   * @param cell the value
   * @return the value, with a leading apostrophe on text that starts like a formula
   */
  static Object safe(Object cell) {
    if (cell instanceof CharSequence text
        && !text.isEmpty()
        && FORMULA_STARTS.indexOf(text.charAt(0)) >= 0) {
      return "'%s".formatted(text);
    }
    return cell;
  }
}
