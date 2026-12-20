package dev.manish.dishpatch.printing.domain;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * How receipt text becomes printer bytes. The printers read one byte per character from their
 * active code table, so every character must become exactly one byte.
 */
public enum ReceiptCharset {

  /** Accents folded to plain ASCII. Works on every printer; the default. */
  ASCII(StandardCharsets.US_ASCII),

  /**
   * Western European accents kept as Windows-1252, with the printer's matching code table selected
   * by ESC t. The table number differs per printer model, so it comes from the location's settings.
   */
  WINDOWS_1252(Charset.forName("windows-1252"));

  private final Charset charset;

  /** Binds the option to the JDK charset that encodes it. */
  ReceiptCharset(Charset charset) {
    this.charset = charset;
  }

  /** The JDK charset that encodes this option. */
  Charset charset() {
    return charset;
  }
}
