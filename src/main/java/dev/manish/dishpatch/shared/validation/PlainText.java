package dev.manish.dishpatch.shared.validation;

/**
 * Patterns for free text that is saved as typed and escaped where it is shown (BR-012). Null bytes
 * and other control characters (C0 and C1) are refused: PostgreSQL cannot store a null byte in
 * text, and the rest have no place in a name, a note or an address. Use them with {@code @Pattern}.
 */
public final class PlainText {

  // Control characters (Unicode category Cc) spelled as hex ranges rather than \p{Cc}: the patterns
  // are published in the OpenAPI document, whose clients read them as ECMA-262 regular expressions.

  /** One line of text, such as a name or an address line: no control characters at all. */
  public static final String ONE_LINE = "[^\\x00-\\x1F\\x7F-\\x9F]*";

  /** A note that may run over several lines: tabs and line breaks only. */
  public static final String LINES = "[^\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F-\\x9F]*";

  private PlainText() {}
}
