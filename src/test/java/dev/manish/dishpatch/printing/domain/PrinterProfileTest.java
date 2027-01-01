package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PrinterProfileTest {

  @Test
  void hsposHsC830ulwb_holds44ColumnsInside528Dots() {
    assertThat(PrinterProfile.HSPOS_HS_C830ULWB.name()).isEqualTo("HSPOS HS-C830ULWB 80 mm");
    assertThat(PrinterProfile.HSPOS_HS_C830ULWB.columns()).isEqualTo(44);
    assertThat(PrinterProfile.HSPOS_HS_C830ULWB.printAreaDots()).isEqualTo(528);
  }

  @Test
  void forReceipts_usesTheWholePaperAndSpacesTheLines() {
    PrinterProfile receipts = PrinterProfile.HSPOS_HS_C830ULWB.forReceipts();

    assertThat(receipts.columns()).isEqualTo(48);
    assertThat(receipts.lineDots(LineStyle.NORMAL)).isEqualTo(40);
    assertThat(receipts.lineDots(LineStyle.NORMAL.withTall())).isEqualTo(64);
  }

  @ParameterizedTest
  @CsvSource({
    "0, 12, 0, wider",
    "576, 0, 0, wider",
    "576, 12, -1, wider",
    "48, 12, 24, wider",
    "40, 12, 10, two columns"
  })
  void constructor_impossibleGeometry_isRefused(
      int headDots, int dotsPerColumn, int marginDots, String message) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PrinterProfile("bad", headDots, dotsPerColumn, marginDots, 16, 0, 0))
        .withMessageContaining(message);
  }

  @Test
  void constructor_codeTableOutOfRange_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PrinterProfile("bad", 576, 12, 24, 256, 0, 0))
        .withMessageContaining("defaultCodeTable");
  }

  @Test
  void constructor_cutFeedOutOfRange_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PrinterProfile("bad", 576, 12, 24, 16, -1, 0))
        .withMessageContaining("cutFeedDots");
  }

  @Test
  void constructor_lineGapOutOfRange_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PrinterProfile("bad", 576, 12, 24, 16, 0, 256))
        .withMessageContaining("lineGapDots");
  }
}
