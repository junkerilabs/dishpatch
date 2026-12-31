package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.io.ByteArrayOutputStream;

/**
 * Fluent builder for the ESC/POS commands the HSPOS cloud printers take (Cloud Printer User Manual
 * V2, section 9). Use one instance per document and call {@link #build()} once.
 *
 * <p>No ESC/POS library is used: the maintained candidates are inactive, and the printers need only
 * the handful of commands below. Barcodes and QR codes are left out until a real need and a checked
 * printer support them.
 */
public final class EscPosBuilder {

  private static final int ESC = 0x1b;
  private static final int GS = 0x1d;
  private static final int MAX_SIZE = 8;

  /**
   * The printers count line height in 1/360 inch, and a dot is 1/203 inch. Read as dots, a line of
   * 40 comes out at about 22 and runs into the next one.
   */
  private static final double LINE_UNITS_PER_DOT = 360.0 / 203;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ReceiptCharset charset;
  private final int codeTable;

  /**
   * Starts an empty document.
   *
   * @param charset how text is encoded
   * @param codeTable the ESC t table number selected for {@link ReceiptCharset#WINDOWS_1252}
   */
  public EscPosBuilder(ReceiptCharset charset, int codeTable) {
    this.charset = requireNonNull(charset, "charset");
    this.codeTable = checkByte(codeTable, "codeTable");
  }

  /**
   * ESC @ resets the printer to a known state; every document starts with it. The reset also
   * restores the default code table, so Windows-1252 selects its table again with ESC t.
   */
  public EscPosBuilder initialize() {
    raw(ESC, '@');
    if (charset == ReceiptCharset.WINDOWS_1252) {
      raw(ESC, 't', codeTable);
    }
    return this;
  }

  /**
   * GS L and GS W: left margin and print-area width in dots, so content is inset from the edges.
   */
  public EscPosBuilder printArea(int leftDots, int widthDots) {
    checkShort(leftDots, "leftDots");
    checkShort(widthDots, "widthDots");
    raw(GS, 'L', leftDots & 0xff, leftDots >> 8);
    return raw(GS, 'W', widthDots & 0xff, widthDots >> 8);
  }

  /** ESC a: justification for the following lines. */
  public EscPosBuilder align(Alignment alignment) {
    int n =
        switch (requireNonNull(alignment, "alignment")) {
          case LEFT -> 0;
          case CENTER -> 1;
          case RIGHT -> 2;
        };
    return raw(ESC, 'a', n);
  }

  /** ESC E: bold on or off. */
  public EscPosBuilder bold(boolean on) {
    return raw(ESC, 'E', on ? 1 : 0);
  }

  /** GS B: white on black. Printers without it print normally. */
  public EscPosBuilder inverted(boolean on) {
    return raw(GS, 'B', on ? 1 : 0);
  }

  /** GS !: character width and height multipliers from 1 to 8; 1 by 1 is normal size. */
  public EscPosBuilder size(int width, int height) {
    if (width < 1 || width > MAX_SIZE || height < 1 || height > MAX_SIZE) {
      throw new IllegalArgumentException(
          "size must be between 1 and 8, got %d by %d".formatted(width, height));
    }
    return raw(GS, '!', (width - 1) << 4 | (height - 1));
  }

  /** ESC 3: the height of the following lines, in dots, with the space under them. */
  public EscPosBuilder lineHeight(int dots) {
    return raw(ESC, '3', checkByte((int) Math.round(dots * LINE_UNITS_PER_DOT), "line height"));
  }

  /** ESC 2: the printer's own line height again. */
  public EscPosBuilder defaultLineHeight() {
    return raw(ESC, '2');
  }

  /** Text without a line break, folded and encoded for this builder's charset. */
  public EscPosBuilder text(String text) {
    out.writeBytes(ReceiptText.encode(ReceiptText.printable(text, charset), charset));
    return this;
  }

  /** Text followed by CR LF. */
  public EscPosBuilder line(String text) {
    return text(text).raw('\r', '\n');
  }

  /** An empty line. */
  public EscPosBuilder line() {
    return line("");
  }

  /** ESC d: feeds blank lines. */
  public EscPosBuilder feed(int lines) {
    return raw(ESC, 'd', checkByte(lines, "lines"));
  }

  /** GS V 66: feeds the given dots, then cuts the paper. */
  public EscPosBuilder cut(int feedDots) {
    return raw(GS, 'V', 66, checkByte(feedDots, "feedDots"));
  }

  /**
   * ESC p: opens the cash drawer plugged into the printer (KAN-377), with a pulse of 50 ms on pin 2
   * and 500 ms before the next, which the drawers sold for these printers take.
   */
  public EscPosBuilder openDrawer() {
    return raw(ESC, 'p', 0, 25, 250);
  }

  /** The bytes written so far. */
  public byte[] build() {
    return out.toByteArray();
  }

  /** Appends command bytes as they are; every public command goes through here. */
  private EscPosBuilder raw(int... bytes) {
    for (int b : bytes) {
      out.write(b);
    }
    return this;
  }

  /** Checks that a command argument fits in one byte. */
  static int checkByte(int value, String name) {
    if (value < 0 || value > 0xff) {
      throw new IllegalArgumentException(
          "%s must be between 0 and 255, got %d".formatted(name, value));
    }
    return value;
  }

  /** Checks that a command argument fits in two bytes (low byte first on the wire). */
  private static void checkShort(int value, String name) {
    if (value < 0 || value > 0xffff) {
      throw new IllegalArgumentException(
          "%s must be between 0 and 65535, got %d".formatted(name, value));
    }
  }
}
