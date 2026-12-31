package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lays text out in receipt lines for one printer profile, measuring text exactly as it will print.
 * One instance per document.
 */
public final class ReceiptWriter {

  private static final Pattern WHITESPACE =
      Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

  private final ReceiptCharset charset;
  private final PrinterProfile profile;
  private final List<ReceiptLine> lines = new ArrayList<>();

  /** Starts an empty document for a charset and printer profile. */
  public ReceiptWriter(ReceiptCharset charset, PrinterProfile profile) {
    this.charset = requireNonNull(charset, "charset");
    this.profile = requireNonNull(profile, "profile");
  }

  /** The lines written so far. */
  public List<ReceiptLine> lines() {
    return List.copyOf(lines);
  }

  /** Columns a line in this style holds: half as many when it is double width. */
  public int columns(LineStyle style) {
    return style.wide() ? profile.columns() / 2 : profile.columns();
  }

  /** The text exactly as it will print with this writer's charset. */
  public String printable(String text) {
    return ReceiptText.printable(text, charset);
  }

  /** One normal line, cut to fit. */
  public ReceiptWriter line(String text) {
    return line(text, LineStyle.NORMAL);
  }

  /** One line, cut to fit. */
  public ReceiptWriter line(String text, LineStyle style) {
    String printed = printable(text);
    int width = columns(style);
    lines.add(
        new ReceiptLine(printed.length() > width ? printed.substring(0, width) : printed, style));
    return this;
  }

  /**
   * Normal text with a value after it that stands out: bold and double width. The text is cut so
   * that the value always fits.
   */
  public ReceiptWriter value(String text, String value) {
    String printed = printable(text);
    String shown = printable(value);
    int room = Math.max(profile.columns() - 2 * shown.length(), 0);
    lines.add(
        new ReceiptLine(
            printed.length() > room ? printed.substring(0, room) : printed,
            LineStyle.NORMAL,
            shown));
    return this;
  }

  /** Word-wrapped text with no indent. */
  public ReceiptWriter wrap(String text, LineStyle style) {
    return wrap(text, style, "", "");
  }

  /**
   * Word-wrapped text: the first line starts with {@code prefix}, the lines after it with {@code
   * hang}. Text that fits on one line keeps its spacing.
   */
  public ReceiptWriter wrap(String text, LineStyle style, String prefix, String hang) {
    int width = columns(style);
    String printed = printable(text);
    if (prefix.length() + printed.length() <= width) {
      return line(prefix + printed, style);
    }
    List<String> wrapped = wrapWords(printed, width - prefix.length());
    if (wrapped.isEmpty()) {
      return this;
    }
    line(prefix + wrapped.getFirst(), style);
    // Re-wrap the rest: the hanging indent can differ from the prefix.
    String rest = String.join(" ", wrapped.subList(1, wrapped.size()));
    for (String continuation : wrapWords(rest, width - hang.length())) {
      line(hang + continuation, style);
    }
    return this;
  }

  /** A full-width line of one character. */
  public ReceiptWriter rule(char character) {
    return line(String.valueOf(character).repeat(profile.columns()));
  }

  /** Left text with right text flush to the edge; left text that does not fit wraps unindented. */
  public ReceiptWriter row(String left, String right, LineStyle style) {
    return row(left, right, style, "");
  }

  /**
   * Left text with right text flush to the edge on the first line. Left text that does not fit
   * wraps onto lines starting with {@code hang}.
   */
  public ReceiptWriter row(String left, String right, LineStyle style, String hang) {
    int width = columns(style);
    String rightText = printable(right);
    String leftText = printable(left);
    int room = width - rightText.length() - (rightText.isEmpty() ? 0 : 1);
    if (leftText.length() <= room) {
      return line(withRight(leftText, rightText, width), style);
    }
    // Break at the last space that leaves the first line within the room.
    int lastSpace = leftText.lastIndexOf(' ', room);
    int cut = lastSpace > hang.length() ? lastSpace : Math.max(room, 0);
    line(withRight(leftText.substring(0, cut), rightText, width), style);
    return wrap(leftText.substring(cut).strip(), style, hang, hang);
  }

  /** Text centred by padding, so an inverted line prints as one solid bar. */
  public ReceiptWriter bar(String text, LineStyle style) {
    int width = columns(style);
    LineStyle left = style.aligned(Alignment.LEFT);
    for (String piece : wrapWords(printable(text), width - 2)) {
      int pad = (width - piece.length()) / 2;
      line(" ".repeat(pad) + piece + " ".repeat(width - pad - piece.length()), left);
    }
    return this;
  }

  /** No trailing spaces when there is nothing on the right. */
  private static String withRight(String left, String right, int width) {
    if (right.isEmpty()) {
      return left;
    }
    return left + " ".repeat(Math.max(width - left.length() - right.length(), 0)) + right;
  }

  /** Greedy word wrap; words longer than the width are split. */
  static List<String> wrapWords(String text, int width) {
    if (width < 1) {
      throw new IllegalArgumentException("width must be positive, got %d".formatted(width));
    }
    List<String> out = new ArrayList<>();
    StringBuilder line = new StringBuilder();
    for (String token : WHITESPACE.splitAsStream(text).filter(w -> !w.isEmpty()).toList()) {
      String word = token;
      while (word.length() > width) {
        if (!line.isEmpty()) {
          out.add(line.toString());
          line.setLength(0);
        }
        out.add(word.substring(0, width));
        word = word.substring(width);
      }
      if (!line.isEmpty() && line.length() + 1 + word.length() > width) {
        out.add(line.toString());
        line.setLength(0);
      }
      if (!line.isEmpty()) {
        line.append(' ');
      }
      line.append(word);
    }
    if (!line.isEmpty()) {
      out.add(line.toString());
    }
    return out;
  }
}
