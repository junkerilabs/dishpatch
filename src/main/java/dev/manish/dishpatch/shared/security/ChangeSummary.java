package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes an {@link AuditEvent}'s detail for a change: each value that differs, with what it was and
 * what it became, such as {@code Price: 29.00 to 39.00; Name: Starter to Basic} (KAN-163). Give it
 * no password, code or key.
 */
public final class ChangeSummary {

  private static final String NOTHING = "none";

  private final List<String> changes = new ArrayList<>();

  /**
   * Adds a value that may have changed; nothing is written when it did not.
   *
   * @param label what the value is, as a person reads it
   * @param before the old value, or {@code null} for none
   * @param after the new value, or {@code null} for none
   * @return this summary
   */
  public ChangeSummary add(String label, Object before, Object after) {
    String was = shown(before);
    String is = shown(after);
    if (!was.equals(is)) {
      changes.add("%s: %s to %s".formatted(label, was, is));
    }
    return this;
  }

  /**
   * Adds a few words as they are.
   *
   * @param words what else a reader should know, such as when the change starts
   * @return this summary
   */
  public ChangeSummary note(String words) {
    changes.add(words);
    return this;
  }

  /**
   * The text for {@link AuditEvent#withDetail(String)}.
   *
   * @return the changes, or {@code Nothing changed}
   */
  public String text() {
    return changes.isEmpty() ? "Nothing changed" : String.join("; ", changes);
  }

  private static String shown(Object value) {
    return switch (value) {
      case null -> NOTHING;
      case Money money -> "%s %s".formatted(money.amount().toPlainString(), money.currency());
      case BigDecimal number -> number.stripTrailingZeros().toPlainString();
      default -> value.toString();
    };
  }
}
