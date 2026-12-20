package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.ReceiptCharset.ASCII;
import static dev.manish.dishpatch.printing.domain.ReceiptCharset.WINDOWS_1252;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** The cases from the legacy "receipt text encoding" tests, plus the edges they left out. */
class ReceiptTextTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          CRÈME BRÛLÉE              | CREME BRULEE
          Jalapeño “mild” – ½ off…  | Jalapeno "mild" - 1/2 off...
          Straße Œuf ø              | Strasse OEuf o
          Pad Thai 🌶               | Pad Thai ?
          Ça coûte 5 €              | Ca coute 5 EUR
          Ωmega                     | ?mega
          """)
  void printable_ascii_foldsToPlainAscii(String text, String expected) {
    assertThat(ReceiptText.printable(text, ASCII)).isEqualTo(expected);
  }

  @Test
  void printable_combiningAccent_countsAsOneCharacter() {
    String decomposed = "Cafe\u0301"; // "e" followed by a combining acute accent

    assertThat(ReceiptText.printable(decomposed, ASCII)).isEqualTo("Cafe");
    assertThat(ReceiptText.printable(decomposed, WINDOWS_1252)).isEqualTo("Café");
  }

  @Test
  void printable_loneCombiningAccent_printsAsQuestionMark() {
    String loneAccent = "\u0301x"; // a combining acute accent with no letter before it

    assertThat(ReceiptText.printable(loneAccent, ASCII)).isEqualTo("?x");
  }

  @Test
  void printable_windows1252_keepsWesternAccents() {
    assertThat(ReceiptText.printable("Crème Brûlée € “ok”", WINDOWS_1252))
        .isEqualTo("Crème Brûlée € “ok”");
  }

  @Test
  void printable_windows1252_foldsWhatTheTableLacks() {
    assertThat(ReceiptText.printable("Łódź Ωmega 🌶", WINDOWS_1252)).isEqualTo("Lódz ?mega ?");
  }

  @ParameterizedTest
  @EnumSource(ReceiptCharset.class)
  void printable_hostileText_neverKeepsControlCharacters(ReceiptCharset charset) {
    // ESC p opens the cash drawer; GS V cuts the paper; U+0085 is a C1 control.
    String hostile = "Al\u001bp\u0000\u0019 ok\u001dVB\u007fx\u0085"; // control characters

    assertThat(ReceiptText.printable(hostile, charset)).isEqualTo("Al p   ok VB x ");
  }

  @Test
  void encode_windows1252_writesOneBytePerCharacter() {
    assertThat(ReceiptText.encode("È€…", WINDOWS_1252)).containsExactly(0xc8, 0x80, 0x85);
  }

  @ParameterizedTest
  @EnumSource(ReceiptCharset.class)
  void encode_unprintedText_replacesWhatTheCharsetLacksAndControls(ReceiptCharset charset) {
    assertThat(ReceiptText.encode("a\u001bΩ🌶", charset)).containsExactly('a', ' ', '?', '?');
  }

  @Test
  void encode_ascii_replacesAccents() {
    assertThat(ReceiptText.encode("é", ASCII)).containsExactly('?');
  }
}
