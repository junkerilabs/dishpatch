package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class EscPosRendererTest {

  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB;

  @Test
  void render_documentEndingStyled_resetsEveryStyleBeforeTheCut() {
    LineStyle last = LineStyle.NORMAL.aligned(Alignment.RIGHT).withBold().withInverted().withTall();

    byte[] bytes =
        EscPosRenderer.render(
            List.of(new ReceiptLine("END", last)), PROFILE, ReceiptCharset.ASCII, 16);

    assertThat(bytes)
        .endsWith(
            0x1b, 'a', 2, 0x1b, 'E', 1, 0x1d, '!', 0x01, 0x1d, 'B', 1, 'E', 'N', 'D', 0x0d, 0x0a,
            0x1d, 'B', 0, 0x1b, 'E', 0, 0x1d, '!', 0x00, 0x1b, 'a', 0, 0x1b, 'd', 3, 0x1d, 'V', 66,
            0);
  }

  @Test
  void render_emptyDocument_onlyInitializesFeedsAndCuts() {
    byte[] bytes = EscPosRenderer.render(List.of(), PROFILE, ReceiptCharset.ASCII, 16);

    assertThat(bytes)
        .containsExactly(
            0x1b, '@', 0x1d, 'L', 24, 0, 0x1d, 'W', 0x10, 0x02, 0x1b, 'd', 1, 0x1b, 'd', 3, 0x1d,
            'V', 66, 0);
  }

  @Test
  void render_tallOnlyThenWideOnly_changesSizeEachTime() {
    List<ReceiptLine> lines =
        List.of(
            new ReceiptLine("a", LineStyle.NORMAL.withTall()),
            new ReceiptLine("b", LineStyle.NORMAL.withWide()));

    byte[] bytes = EscPosRenderer.render(lines, PROFILE, ReceiptCharset.ASCII, 16);

    assertThat(bytes)
        .containsSubsequence(0x1d, '!', 0x01, 'a')
        .containsSubsequence(0x1d, '!', 0x10, 'b');
  }
}
