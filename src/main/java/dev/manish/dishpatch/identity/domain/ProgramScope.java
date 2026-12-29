package dev.manish.dishpatch.identity.domain;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** One thing an outside program may be allowed to do in a restaurant (KAN-372). */
public enum ProgramScope {

  /** Reads the restaurant's information. */
  READ(
      "restaurant:read",
      "Read this restaurant's information, such as its menu, orders and sales. It can't change"
          + " anything.");

  private final String value;
  private final String description;

  /** Binds each scope to its name in the protocol and to what the approval page says. */
  ProgramScope(String value, String description) {
    this.value = value;
    this.description = description;
  }

  /**
   * The scope's name in requests and tokens.
   *
   * @return the name
   */
  public String value() {
    return value;
  }

  /**
   * What the scope allows, for the person who approves it.
   *
   * @return a sentence or two in plain words
   */
  public String description() {
    return description;
  }

  /**
   * The scope with a name.
   *
   * @param value the name in requests and tokens
   * @return the scope, or empty when there is none
   */
  public static Optional<ProgramScope> of(String value) {
    return Arrays.stream(values()).filter(scope -> scope.value.equals(value)).findFirst();
  }

  /**
   * The names of every scope.
   *
   * @return the names
   */
  public static List<String> allValues() {
    return Arrays.stream(values()).map(ProgramScope::value).toList();
  }

  /**
   * The scopes with these names, in the order they are declared. A name that no longer exists is
   * left out.
   *
   * @param values the names
   * @return the scopes
   */
  public static List<ProgramScope> among(Collection<String> values) {
    return Arrays.stream(values()).filter(scope -> values.contains(scope.value)).toList();
  }
}
