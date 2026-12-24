package dev.manish.dishpatch.shared.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
    if (!Objects.equals(before, after)) {
      changes.add("%s: %s to %s".formatted(label, shown(before), shown(after)));
    }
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

  private static Object shown(Object value) {
    return value == null ? NOTHING : value;
  }
}
