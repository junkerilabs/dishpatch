package dev.manish.dishpatch.shared.validation;

/**
 * Patterns for free text that is saved as typed and escaped where it is shown (BR-012). Null bytes
 * and other control characters (C0 and C1) are refused: PostgreSQL cannot store a null byte in
 * text, and the rest have no place in a name, a note or an address. Use them with {@code @Pattern}.
 */
public final class PlainText {

  /** One line of text, such as a name or an address line: no control characters at all. */
  public static final String ONE_LINE = "[^\\p{Cc}]*";

  /** A note that may run over several lines: tabs and line breaks only. */
  public static final String LINES = "[\\P{Cc}\\t\\n\\r]*";

  private PlainText() {}
}
