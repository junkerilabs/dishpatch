package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class EscPosBuilderTest {

  /** The same steps as {@code commands()} in the golden README. */
  private static byte[] commands(ReceiptCharset charset) {
    PrinterProfile profile = PrinterProfile.HSPOS_HS_C830ULWB;
    return new EscPosBuilder(charset, 16)
        .initialize()
        .printArea(profile.marginDots(), profile.printAreaDots())
        .align(Alignment.CENTER)
        .bold(true)
        .size(2, 2)
        .line("CAFÉ CRÈME — №1")
        .size(1, 1)
        .bold(false)
        .align(Alignment.RIGHT)
        .line("Ünïcode ß œ € …")
        .align(Alignment.LEFT)
        .inverted(true)
        .text("tab\there\u001bnope")
        .line()
        .inverted(false)
        .size(8, 1)
        .line("big")
        .size(3, 8)
        .feed(2)
        .cut(0)
        .cut(66)
        .build();
  }

  @ParameterizedTest
  @CsvSource({"ASCII, commands-ascii.bin", "WINDOWS_1252, commands-windows-1252.bin"})
  void build_legacyReferenceSteps_matchesLegacyBytes(ReceiptCharset charset, String golden) {
    assertThat(commands(charset)).isEqualTo(GoldenPrints.read(golden));
  }

  @Test
  void initialize_ascii_resetsWithoutSelectingCodeTable() {
    assertThat(new EscPosBuilder(ReceiptCharset.ASCII, 16).initialize().build())
        .containsExactly(0x1b, '@');
  }

  @Test
  void initialize_windows1252_selectsTheConfiguredCodeTable() {
    assertThat(new EscPosBuilder(ReceiptCharset.WINDOWS_1252, 32).initialize().build())
        .containsExactly(0x1b, '@', 0x1b, 't', 32);
  }

  @Test
  void printArea_largeValues_areLittleEndian() {
    assertThat(new EscPosBuilder(ReceiptCharset.ASCII, 0).printArea(0x0102, 0xffff).build())
        .containsExactly(0x1d, 'L', 0x02, 0x01, 0x1d, 'W', 0xff, 0xff);
  }

  @Test
  void line_customerText_neverEmitsControlBytes() {
    byte[] bytes = new EscPosBuilder(ReceiptCharset.ASCII, 0).line("A\u001bpB\u001dV").build();

    assertThat(bytes).containsExactly('A', ' ', 'p', 'B', ' ', 'V', '\r', '\n');
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 256})
  void constructor_codeTableOutOfRange_isRefused(int codeTable) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new EscPosBuilder(ReceiptCharset.WINDOWS_1252, codeTable))
        .withMessageContaining("codeTable");
  }

  @ParameterizedTest
  @CsvSource({"0, 1", "9, 1", "1, 0", "1, 9"})
  void size_outOfRange_isRefused(int width, int height) {
    EscPosBuilder builder = new EscPosBuilder(ReceiptCharset.ASCII, 0);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> builder.size(width, height))
        .withMessageContaining("size");
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 256})
  void feed_outOfRange_isRefused(int lines) {
    EscPosBuilder builder = new EscPosBuilder(ReceiptCharset.ASCII, 0);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> builder.feed(lines))
        .withMessageContaining("lines");
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 256})
  void cut_outOfRange_isRefused(int feedDots) {
    EscPosBuilder builder = new EscPosBuilder(ReceiptCharset.ASCII, 0);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> builder.cut(feedDots))
        .withMessageContaining("feedDots");
  }

  @ParameterizedTest
  @CsvSource({"-1, 0, leftDots", "65536, 0, leftDots", "0, -1, widthDots", "0, 65536, widthDots"})
  void printArea_outOfRange_isRefused(int left, int width, String name) {
    EscPosBuilder builder = new EscPosBuilder(ReceiptCharset.ASCII, 0);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> builder.printArea(left, width))
        .withMessageContaining(name);
  }

  @ParameterizedTest
  @EnumSource(Alignment.class)
  void align_eachAlignment_sendsItsNumber(Alignment alignment) {
    byte[] bytes = new EscPosBuilder(ReceiptCharset.ASCII, 0).align(alignment).build();

    assertThat(bytes[2]).isEqualTo((byte) java.util.List.of(Alignment.values()).indexOf(alignment));
  }
}
