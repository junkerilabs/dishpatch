package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

class CsvExportTest {

  @ParameterizedTest
  @ValueSource(strings = {"=SUM(A1)", "+1", "-1", "@cmd", "\tx", "\rx"})
  void safe_turnsFormulaStartsIntoText(String cell) {
    assertThat(CsvExport.safe(cell)).isEqualTo("'" + cell);
  }

  @Test
  void safe_leavesOtherValuesAlone() {
    assertThat(CsvExport.safe("Ana")).isEqualTo("Ana");
    assertThat(CsvExport.safe("")).isEqualTo("");
    assertThat(CsvExport.safe(new BigDecimal("-2.00"))).isEqualTo(new BigDecimal("-2.00"));
    assertThat(CsvExport.safe(null)).isNull();
  }

  @Test
  void write_quotesWhatNeedsIt_underTheHeader() throws Exception {
    StringWriter out = new StringWriter();

    CsvExport.write(
        out,
        List.of("name", "note", "amount"),
        List.of(
            Arrays.asList("Ana, Bo", "=1+1", new BigDecimal("2.50")), Arrays.asList("C", null, 1)));

    assertThat(out.toString()).isEqualTo("name,note,amount\r\n\"Ana, Bo\",'=1+1,2.50\r\nC,,1\r\n");
  }

  @Test
  void download_streamsTheFileAsAttachment() throws Exception {
    ResponseEntity<StreamingResponseBody> response =
        CsvExport.download("uses.csv", List.of("a"), List.of(List.of("x")));
    ByteArrayOutputStream out = new ByteArrayOutputStream();

    response.getBody().writeTo(out);

    assertThat(response.getHeaders().getContentType()).isEqualTo(CsvExport.TEXT_CSV);
    assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"uses.csv\"");
    assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("a\r\nx\r\n");
  }
}
