package dev.manish.dishpatch.printing.domain;

import static java.util.Map.entry;

import java.nio.charset.CharsetEncoder;
import java.text.Normalizer;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Turns text into what the printer prints one column per character. Customer-typed names and notes
 * pass through here, so control characters never reach the printer: a raw ESC or GS byte would let
 * text run printer commands such as cutting the paper.
 */
public final class ReceiptText {

  private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{Mn}+");

  /** Letters and symbols that NFD cannot split into a base letter and an accent. */
  private static final Map<Integer, String> FOLDS =
      Map.ofEntries(
          entry(0x00df, "ss"),
          entry(0x1e9e, "SS"),
          entry(0x00e6, "ae"),
          entry(0x00c6, "AE"),
          entry(0x0153, "oe"),
          entry(0x0152, "OE"),
          entry(0x00f8, "o"),
          entry(0x00d8, "O"),
          entry(0x0111, "d"),
          entry(0x0110, "D"),
          entry(0x00f0, "d"),
          entry(0x00d0, "D"),
          entry(0x0142, "l"),
          entry(0x0141, "L"),
          entry(0x00fe, "th"),
          entry(0x00de, "TH"),
          entry(0x0131, "i"),
          entry(0x2018, "'"),
          entry(0x2019, "'"),
          entry(0x201a, ","),
          entry(0x201c, "\""),
          entry(0x201d, "\""),
          entry(0x201e, "\""),
          entry(0x2013, "-"),
          entry(0x2014, "-"),
          entry(0x2212, "-"),
          entry(0x2026, "..."),
          entry(0x2022, "*"),
          entry(0x00b7, "-"),
          entry(0x00a0, " "),
          entry(0x00d7, "x"),
          entry(0x00bd, "1/2"),
          entry(0x00bc, "1/4"),
          entry(0x00be, "3/4"),
          entry(0x00a9, "(C)"),
          entry(0x00ae, "(R)"),
          entry(0x2122, "TM"),
          entry(0x20ac, "EUR"),
          entry(0x00a2, "c"),
          entry(0x00b0, "o"));

  /** Static helpers only. */
  private ReceiptText() {}

  /**
   * The text exactly as it will print, one character per column. Measure and pad this, not the
   * input: folding can change the length ("…" becomes "...").
   */
  public static String printable(String text, ReceiptCharset charset) {
    CharsetEncoder encoder = charset.charset().newEncoder();
    StringBuilder out = new StringBuilder(text.length());
    Normalizer.normalize(text, Normalizer.Form.NFC)
        .codePoints()
        .forEach(codePoint -> {
          if (!isControl(codePoint)
              && Character.isBmpCodePoint(codePoint)
              && encoder.canEncode((char) codePoint)) {
            out.appendCodePoint(codePoint);
          } else {
            out.append(fold(codePoint));
          }
        });
    return out.toString();
  }

  /**
   * One byte per character of already printable text. A character the charset cannot encode prints
   * as "?" and a control character as a space, even if a caller skipped {@link #printable}.
   */
  public static byte[] encode(String printable, ReceiptCharset charset) {
    StringBuilder safe = new StringBuilder(printable.length());
    printable
        .codePoints()
        .forEach(codePoint -> safe.appendCodePoint(isControl(codePoint) ? ' ' : codePoint));
    // String.getBytes replaces what the charset cannot encode with its default "?" byte.
    return safe.toString().getBytes(charset.charset());
  }

  /**
   * A character the charset cannot encode, as plain ASCII: possibly several characters, or "?".
   * Plain ASCII never gets here, and no character decomposes into a control character.
   */
  private static String fold(int codePoint) {
    // Line breaks are the builder's job; text never carries control characters.
    if (isControl(codePoint)) {
      return " ";
    }
    String stripped =
        COMBINING_MARKS
            .matcher(Normalizer.normalize(Character.toString(codePoint), Normalizer.Form.NFD))
            .replaceAll("");
    if (!stripped.isEmpty() && stripped.chars().allMatch(c -> c < 0x80)) {
      return stripped;
    }
    return FOLDS.getOrDefault(codePoint, "?");
  }

  /** C0 and C1 controls and DEL: never printed as they are. */
  private static boolean isControl(int codePoint) {
    return Character.getType(codePoint) == Character.CONTROL;
  }
}
