package dev.manish.dishpatch.shared.persistence;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The conditions a list's filters add to its SQL and the values they bind. Only the filters in use
 * reach the SQL, so the planner sees plain conditions it can match to an index rather than {@code
 * (:value IS NULL OR ...)}. Conditions are fixed text from the calling class, never request input.
 */
public final class SqlFilters {

  private final List<String> conditions = new ArrayList<>();
  private final Map<String, Object> values = new HashMap<>();

  /**
   * Adds a condition and its one value when the value is present.
   *
   * @param value the value, or {@code null} to leave the condition out
   * @param condition the condition, naming the value as {@code :name}
   * @param name the value's name
   */
  public void add(Object value, String condition, String name) {
    if (value != null) {
      add(condition, Map.of(name, value));
    }
  }

  /**
   * Adds a condition with the values it names.
   *
   * @param condition the condition
   * @param named the values, by name; none for a condition without values
   */
  public void add(String condition, Map<String, Object> named) {
    conditions.add(condition);
    values.putAll(named);
  }

  /**
   * The conditions as the end of a {@code WHERE} clause, each after {@code AND}.
   *
   * @return the text, empty when no filter is in use
   */
  public String where() {
    return conditions.stream().map(" AND %s"::formatted).reduce("", String::concat);
  }

  /**
   * The values the conditions name.
   *
   * @return the values, by name
   */
  public Map<String, Object> values() {
    return values;
  }
}
