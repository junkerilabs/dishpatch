package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReceiptWriterTest {

  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB;
  private static final LineStyle NORMAL = LineStyle.NORMAL;

  private static ReceiptWriter writer() {
    return new ReceiptWriter(ReceiptCharset.ASCII, PROFILE);
  }

  /** The same steps as {@code layout()} in the golden README. */
  private static byte[] layout(ReceiptCharset charset) {
    ReceiptWriter writer = new ReceiptWriter(charset, PROFILE);
    writer
        .bar("PICKUP", NORMAL.withInverted().withBold().withTall().withWide())
        .line("Crème Brûlée Café", NORMAL.aligned(Alignment.CENTER).withBold())
        .rule('-')
        .row("2x Spicy Chicken Sandwich with extra pickles and a very long name", "$25.98", NORMAL)
        .row("1x Fries", "$3.50", NORMAL, "   ")
        .row("Total", "$29.48", NORMAL.withBold().withWide())
        .wrap(
            "Note: please ring the doorbell twice and leave the bag by the blue door",
            NORMAL,
            "  > ",
            "    ")
        .wrap("Short note", NORMAL, "  > ", "  > ")
        .line("x".repeat(60))
        .rule('=');
    return EscPosRenderer.render(writer.lines(), PROFILE, charset, 16);
  }

  @ParameterizedTest
  @CsvSource({"ASCII, layout-ascii.bin", "WINDOWS_1252, layout-windows-1252.bin"})
  void render_legacyReferenceLayout_matchesLegacyBytes(ReceiptCharset charset, String golden) {
    assertThat(layout(charset)).isEqualTo(GoldenPrints.read(golden));
  }

  @Test
  void columns_wideStyle_holdsHalfAsMany() {
    assertThat(writer().columns(NORMAL)).isEqualTo(44);
    assertThat(writer().columns(NORMAL.withWide())).isEqualTo(22);
  }

  @Test
  void line_tooLong_isCutToTheWidth() {
    List<ReceiptLine> lines = writer().line("y".repeat(50)).lines();

    assertThat(lines).singleElement().extracting(ReceiptLine::text).isEqualTo("y".repeat(44));
  }

  @Test
  void line_withoutStyle_isNormal() {
    assertThat(writer().line("hi").lines()).containsExactly(new ReceiptLine("hi", NORMAL));
  }

  @Test
  void row_withoutRightText_hasNoTrailingSpaces() {
    assertThat(writer().row("Left", "", NORMAL).lines())
        .containsExactly(new ReceiptLine("Left", NORMAL));
  }

  @Test
  void row_leftTextWithoutSpaces_breaksAtTheRoom() {
    List<ReceiptLine> lines = writer().row("z".repeat(50), "$1.00", NORMAL).lines();

    assertThat(lines)
        .extracting(ReceiptLine::text)
        .containsExactly("z".repeat(38) + " $1.00", "z".repeat(12));
  }

  @Test
  void row_rightTextWiderThanTheLine_keepsTheRightText() {
    List<ReceiptLine> lines = writer().row("Item", "9".repeat(45), NORMAL).lines();

    assertThat(lines).extracting(ReceiptLine::text).containsExactly("9".repeat(44), "Item");
  }

  @Test
  void wrap_withoutIndent_wrapsAtWords() {
    List<ReceiptLine> lines = writer().wrap("word ".repeat(12), NORMAL).lines();

    assertThat(lines)
        .extracting(ReceiptLine::text)
        .containsExactly("word ".repeat(9).strip(), "word ".repeat(3).strip());
  }

  @Test
  void wrap_blankTextAfterLongPrefix_writesNothing() {
    assertThat(writer().wrap(" ".repeat(10), NORMAL, "p".repeat(40), "").lines()).isEmpty();
  }

  @Test
  void bar_centresTheTextAcrossTheWholeLine() {
    List<ReceiptLine> lines = writer().bar("PAID", NORMAL.aligned(Alignment.RIGHT)).lines();

    assertThat(lines)
        .containsExactly(new ReceiptLine(" ".repeat(20) + "PAID" + " ".repeat(20), NORMAL));
  }

  @Test
  void value_textTooLongForIt_isCutSoTheValueFits() {
    // 44 columns, less 2 x 6 for the value in double width.
    assertThat(writer().value("x".repeat(50), "123.45").lines())
        .containsExactly(new ReceiptLine("x".repeat(32), NORMAL, "123.45"));
  }

  @Test
  void lines_returnsCopy() {
    ReceiptWriter writer = writer().line("one");
    List<ReceiptLine> before = writer.lines();

    writer.line("two");

    assertThat(before).hasSize(1);
  }

  @Test
  void wrapWords_wordLongerThanTwoLines_isSplitEvenly() {
    assertThat(ReceiptWriter.wrapWords("ab abcdefgh", 4)).containsExactly("ab", "abcd", "efgh");
  }

  @Test
  void wrapWords_leadingSpaceAndExactMultipleWord_splitsCleanly() {
    assertThat(ReceiptWriter.wrapWords("  abcdefgh ij", 4)).containsExactly("abcd", "efgh", "ij");
  }

  @Test
  void wrapWords_zeroWidth_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> ReceiptWriter.wrapWords("text", 0))
        .withMessageContaining("width");
  }
}
