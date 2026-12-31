package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

  @Test
  void renderInParts_longDocument_splitsAtLines_andOnlyTheLastPartCuts() {
    List<ReceiptLine> lines = new ArrayList<>();
    for (int line = 1; line <= 60; line++) {
      lines.add(new ReceiptLine("line %02d".formatted(line), LineStyle.NORMAL.withBold()));
    }
    int max = 200;

    List<byte[]> parts =
        EscPosRenderer.renderInParts(lines, PROFILE, ReceiptCharset.ASCII, 16, max);

    assertThat(parts).hasSizeGreaterThan(1);
    assertThat(parts).allSatisfy(part -> assertThat(part.length).isLessThanOrEqualTo(max));
    assertThat(parts.getLast()).endsWith(0x1d, 'V', 66, 0);
    assertThat(parts.subList(0, parts.size() - 1))
        .allSatisfy(part ->
            assertThat(new String(part, StandardCharsets.ISO_8859_1))
                .doesNotContain("\u001dVB\u0000"));
    String text =
        parts.stream()
            .map(part -> new String(part, StandardCharsets.US_ASCII))
            .reduce("", String::concat);
    for (int line = 1; line <= 60; line++) {
      assertThat(text).containsOnlyOnce("line %02d".formatted(line));
    }
  }

  @Test
  void renderInParts_atEverySize_keepsEachPartWithinTheLimit() {
    List<ReceiptLine> lines = new ArrayList<>();
    for (int line = 1; line <= 8; line++) {
      lines.add(new ReceiptLine("line %02d".formatted(line), LineStyle.NORMAL));
    }
    int whole = EscPosRenderer.render(lines, PROFILE, ReceiptCharset.ASCII, 16).length;

    for (int max = 1; max < whole; max++) {
      int limit = max;
      try {
        List<byte[]> parts =
            EscPosRenderer.renderInParts(lines, PROFILE, ReceiptCharset.ASCII, 16, limit);
        assertThat(parts)
            .as("parts at a limit of %d bytes", limit)
            .allSatisfy(part -> assertThat(part.length).isLessThanOrEqualTo(limit));
      } catch (IllegalArgumentException tooSmall) {
        assertThat(tooSmall).hasMessageContaining("single line");
      }
    }
  }

  @Test
  void renderInParts_documentThatFits_isOnePart_sameAsRender() {
    List<ReceiptLine> lines = List.of(new ReceiptLine("short", LineStyle.NORMAL));

    assertThat(EscPosRenderer.renderInParts(lines, PROFILE, ReceiptCharset.ASCII, 16, 16_000))
        .singleElement()
        .isEqualTo(EscPosRenderer.render(lines, PROFILE, ReceiptCharset.ASCII, 16));
  }

  /** The bytes of a value line, and the line height of each size, as a real printer took them. */
  @Test
  void render_receiptProfile_setsLineHeightsAndPrintsTheValueLarge() {
    List<ReceiptLine> lines =
        List.of(
            new ReceiptLine("A: ", LineStyle.NORMAL, "7"),
            new ReceiptLine("b", LineStyle.NORMAL),
            new ReceiptLine("C", LineStyle.NORMAL.withTall()));

    byte[] bytes = EscPosRenderer.render(lines, PROFILE.forReceipts(), ReceiptCharset.ASCII, 16);

    assertThat(bytes)
        .containsExactly(
            0x1b, '@', 0x1d, 'L', 0, 0, 0x1d, 'W', 0x40, 0x02, 0x1b, 'd', 1, //
            0x1b, '3', 71, 'A', ':', ' ', 0x1b, 'E', 1, 0x1d, '!', 0x10, '7', 0x0d, 0x0a, //
            0x1b, 'E', 0, 0x1d, '!', 0x00, 'b', 0x0d, 0x0a, //
            0x1b, '3', 113, 0x1d, '!', 0x01, 'C', 0x0d, 0x0a, 0x1d, '!', 0x00, //
            0x1b, '2', 0x1b, 'd', 3, 0x1d, 'V', 66, 0);
  }

  @Test
  void render_valueOnStyledLine_keepsTheStyleAndEndsPlain() {
    ReceiptLine line = new ReceiptLine("A", LineStyle.NORMAL.withBold().withWide(), "7");

    byte[] bytes = EscPosRenderer.render(List.of(line), PROFILE, ReceiptCharset.ASCII, 16);

    assertThat(bytes)
        .endsWith(
            0x1b, 'E', 1, 0x1d, '!', 0x10, 'A', '7', 0x0d, 0x0a, 0x1b, 'E', 0, 0x1d, '!', 0x00,
            0x1b, 'd', 3, 0x1d, 'V', 66, 0);
  }
}
