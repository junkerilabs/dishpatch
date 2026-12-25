package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The CSV exports: formula-safe cells, quoting, and the row limit. */
class CsvExportTest {

  @ParameterizedTest(name = "[{0}] is written as [{1}]")
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      textBlock =
          """
          =SUM(A1:A9)      | '=SUM(A1:A9)
          +1 555 0100      | '+1 555 0100
          -2+3             | '-2+3
          @cmd             | '@cmd
          Ana Smith        | Ana Smith
          a=b              | a=b
          """)
  void cell_quotesTextThatCouldStartFormulas(String text, String written) {
    assertThat(CsvExport.cell(text)).isEqualTo(written);
  }

  @Test
  void cell_quotesTabAndLineBreakStarts() {
    assertThat(CsvExport.cell("\tx")).isEqualTo("'\tx");
    assertThat(CsvExport.cell("\rx")).isEqualTo("'\rx");
    assertThat(CsvExport.cell("\nx")).isEqualTo("'\nx");
  }

  @Test
  void cell_quotesFormulasBehindSpaces_butLeavesOtherSpacedText() {
    assertThat(CsvExport.cell("  =1+1")).isEqualTo("'  =1+1");
    assertThat(CsvExport.cell(" \n@SUM(A1)")).isEqualTo("' \n@SUM(A1)");
    assertThat(CsvExport.cell("  Ana")).isEqualTo("  Ana");
    assertThat(CsvExport.cell("   ")).isEqualTo("   ");
  }

  @Test
  void cell_leavesNumbersAndNulls() {
    assertThat(CsvExport.cell(-120)).isEqualTo(-120);
    assertThat(CsvExport.cell("")).isEqualTo("");
    assertThat(CsvExport.cell(null)).isNull();
  }

  @Test
  void table_writesTheHeaderAndQuotedRows_upToItsLimit() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Instant at = Instant.parse("2026-12-21T05:30:00Z");

    try (CsvExport.Table table = new CsvExport.Table(out, List.of("Date", "Member", "Points"), 2)) {
      assertThat(table.add(at, "Smith, Ana", -40)).isTrue();
      assertThat(table.add(at, "=HYPERLINK(\"x\")", 15)).isTrue();
      assertThat(table.add(at, "One too many", 1)).isFalse();
      table.note("Cut off: more rows exist");
    }

    assertThat(out.toString(StandardCharsets.UTF_8))
        .isEqualTo(
            """
            Date,Member,Points\r
            2026-12-21T05:30:00Z,"Smith, Ana",-40\r
            2026-12-21T05:30:00Z,"'=HYPERLINK(""x"")",15\r
            Cut off: more rows exist\r
            """);
  }
}
